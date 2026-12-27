package com.lilac.service.impl;

import com.lilac.domain.dto.variety.VarietyQueryRequest;
import com.lilac.domain.vo.EstimateSnapshotVO;
import com.lilac.domain.vo.EstimateFormalBatchVO;
import com.lilac.domain.vo.VarietyVO;
import com.lilac.engine.model.NetWorthReadiness;
import com.lilac.service.EstimateSnapshotService;
import com.lilac.service.support.EstimateSnapshotScope;
import com.lilac.service.EstimateFormalBatchService;
import com.lilac.service.FundNetWorthService;
import com.lilac.service.FundSnapshotService;
import com.lilac.service.NetWorthReadinessService;
import com.lilac.service.VarietyService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 晚间净值就绪判定实现，只把当日真的给出过预估的基金算作「该出净值」的对象
 */
@Slf4j
@Service
public class NetWorthReadinessServiceImpl implements NetWorthReadinessService {

    /**
     * 晚间发信的截止时刻兜底值，配置缺省时用 23:00
     */
    private static final String DEFAULT_DEADLINE = "23:00";

    /**
     * 同一只基金两次向上游刷新的最小间隔，秒；必须小于重试 cron 间隔，否则重试会被节流吞掉
     */
    private static final long REFRESH_INTERVAL_SECONDS = 300;

    @Resource
    private EstimateSnapshotService estimateSnapshotService;

    @Resource
    private EstimateFormalBatchService estimateFormalBatchService;

    @Resource
    private FundNetWorthService fundNetWorthService;

    @Resource
    private FundSnapshotService fundSnapshotService;

    @Resource
    private VarietyService varietyService;

    @Resource
    private com.lilac.config.TaskProperties taskProperties;

    /**
     * 上次向上游刷新净值的时刻，按基金代码记，用于节流
     */
    private final Map<String, Long> lastRefreshedAt = new ConcurrentHashMap<>();

    /**
     * 判定净值是否已到齐，只看当日有可对照预估的基金；本来就无法预估的一律不参与等待
     *
     * @param tradeDate 交易日
     * @param now       当前时刻
     * @return 就绪判定
     */
    @Override
    public NetWorthReadiness check(LocalDate tradeDate, LocalDateTime now) {
        return check(tradeDate, now, false);
    }

    /**
     * 判定净值是否已到齐，refresh 为真时先主动刷新净值再判定
     *
     * @param tradeDate 交易日
     * @param now       当前时刻
     * @param refresh   是否先向上游刷新净值
     * @return 就绪判定
     */
    @Override
    public NetWorthReadiness check(LocalDate tradeDate, LocalDateTime now, boolean refresh) {
        NetWorthReadiness readiness = new NetWorthReadiness();
        Map<String, EstimateSnapshotVO> snapshots = evaluableSnapshots(tradeDate);
        readiness.setExpectedCount(snapshots.size());
        if (snapshots.isEmpty()) {
            // 没有可对照的预估就没什么可等的，直接发一封说明情况的晚间邮件
            readiness.setReady(true);
            readiness.setShouldWait(false);
            readiness.setNote("当日没有可对照的预估输出，晚间邮件直接发出");
            return readiness;
        }
        Map<String, VarietyVO> varietyMap = varietyMap(snapshots.keySet());
        List<VarietyVO> targets = new ArrayList<>(varietyMap.size());
        for (String varietyKey : snapshots.keySet()) {
            VarietyVO variety = varietyMap.get(varietyKey);
            if (variety != null && variety.getVarietyCode() != null && !variety.getVarietyCode().isBlank()) {
                targets.add(variety);
            }
        }
        readiness.setExpectedCount(targets.size());
        List<NetWorthReadiness.Pending> pending = collectPending(targets, tradeDate);
        boolean deadlineReached = deadlineReached(tradeDate, now);
        if (refresh && !pending.isEmpty() && !deadlineReached) {
            // 只补还缺的那几只，已到截止就不再打上游，避免白白被限流
            int refreshed = refreshNetWorths(pending);
            if (refreshed > 0) {
                pending = collectPending(targets, tradeDate);
            }
        }
        readiness.setArrivedCount(targets.size() - pending.size());
        readiness.setPending(pending);
        readiness.setReady(pending.isEmpty() || deadlineReached);
        // 已过截止时刻就不再阻塞，否则一只长期停牌的基金会把整封邮件永远拖住
        readiness.setShouldWait(pending.isEmpty() ? false : !deadlineReached);
        readiness.setNote(noteOf(readiness, deadlineReached));
        return readiness;
    }

    /**
     * 逐只比对库内最新净值日期，找出还没到当日的基金
     *
     * @param targets   待判定基金
     * @param tradeDate 交易日
     * @return 未出净值的基金
     */
    private List<NetWorthReadiness.Pending> collectPending(List<VarietyVO> targets, LocalDate tradeDate) {
        List<NetWorthReadiness.Pending> pending = new ArrayList<>();
        for (VarietyVO variety : targets) {
            LocalDate latest = latestNetWorthDate(variety.getVarietyCode());
            if (latest != null && !latest.isBefore(tradeDate)) {
                continue;
            }
            NetWorthReadiness.Pending item = new NetWorthReadiness.Pending();
            item.setCode(variety.getVarietyCode());
            item.setName(variety.getVarietyName());
            item.setLatestDate(latest == null ? null : latest.toString());
            pending.add(item);
        }
        return pending;
    }

    /**
     * 主动向上游刷新仍未出净值的基金，按代码节流，单只失败只告警不影响判定
     *
     * @param pending 未出净值的基金
     * @return 成功刷新的只数
     */
    private int refreshNetWorths(List<NetWorthReadiness.Pending> pending) {
        pruneThrottle();
        int refreshed = 0;
        long nowMillis = System.currentTimeMillis();
        for (NetWorthReadiness.Pending item : pending) {
            String code = item.getCode();
            Long last = lastRefreshedAt.get(code);
            if (last != null && nowMillis - last < REFRESH_INTERVAL_SECONDS * 1000) {
                continue;
            }
            // 先占位再请求，避免并发重试同时打上游
            lastRefreshedAt.put(code, nowMillis);
            try {
                if (fundSnapshotService.refreshNetWorth(code) >= 0) {
                    refreshed++;
                }
            } catch (RuntimeException e) {
                // 单只刷新失败不阻断判定，缺口原因里会写明仍取不到
                log.warn("晚间判定前刷新净值失败 code={}：{}", code, e.getMessage());
            }
        }
        if (refreshed > 0) {
            log.info("晚间判定前刷新净值完成，{} 只", refreshed);
        }
        return refreshed;
    }

    /**
     * 移除过期的刷新节流记录，避免长期驻留
     */
    private void pruneThrottle() {
        long expired = System.currentTimeMillis() - REFRESH_INTERVAL_SECONDS * 1000;
        lastRefreshedAt.entrySet().removeIf(entry -> entry.getValue() < expired);
    }

    /**
     * 拼一句话说明，到齐、等待中、已过截止三种情形各说各的
     *
     * @param readiness        就绪判定
     * @param deadlineReached  是否已过截止时刻
     * @return 说明文字
     */
    private String noteOf(NetWorthReadiness readiness, boolean deadlineReached) {
        if (readiness.getPending().isEmpty()) {
            return "净值已全部到齐（" + readiness.getExpectedCount() + " 只），可以发晚间邮件";
        }
        String detail = "还差 " + readiness.getPending().size() + " 只未出净值";
        if (deadlineReached) {
            return detail + "，已过截止时刻 " + deadline() + "，按当前缺口发送";
        }
        return detail + "，" + readiness.getArrivedCount() + "/" + readiness.getExpectedCount()
                + " 已到齐，等待中（截止 " + deadline() + "）";
    }

    /**
     * 判断是否已过该交易日的截止时刻；跨过零点后视为已过，否则前一天的邮件会被永远拖住
     *
     * @param tradeDate 待判定交易日
     * @param now       当前时刻
     * @return 已到截止返回 true
     */
    private boolean deadlineReached(LocalDate tradeDate, LocalDateTime now) {
        if (tradeDate == null || now.toLocalDate().isAfter(tradeDate)) {
            // 已经是次日，前一天的截止时刻早已过去，不能再以「等待中」阻塞
            return true;
        }
        LocalTime limit = deadlineTime();
        return limit == null || !now.toLocalTime().isBefore(limit);
    }

    /**
     * 取晚间截止时刻，配置非法时返回 null 表示不设截止
     *
     * @return 截止时刻
     */
    private LocalTime deadlineTime() {
        try {
            return LocalTime.parse(deadline());
        } catch (RuntimeException e) {
            log.warn("晚间截止时刻配置非法，按已到截止处理：{}", deadline());
            return null;
        }
    }

    /**
     * 取配置里的晚间截止时刻，未配置时用默认值
     *
     * @return HH:mm 文本
     */
    private String deadline() {
        com.lilac.config.TaskProperties.PointProperties evening =
                taskProperties.getPoints() == null ? null : taskProperties.getPoints().get("EVENING");
        String configured = evening == null ? null : evening.getDeadline();
        return configured == null || configured.isBlank() ? DEFAULT_DEADLINE : configured.trim();
    }

    /**
     * 取当日有可对照输出的预估留存，无法预估的基金不进等待队列
     *
     * @param tradeDate 交易日
     * @return 品种业务主键到留存的映射
     */
    private Map<String, EstimateSnapshotVO> evaluableSnapshots(LocalDate tradeDate) {
        Map<String, EstimateSnapshotVO> map = new LinkedHashMap<>();
        EstimateFormalBatchVO formal = estimateFormalBatchService.find(tradeDate);
        List<EstimateSnapshotVO> rows = formal == null
                ? estimateSnapshotService.listByDate(tradeDate)
                : estimateSnapshotService.listByBatch(formal.getId());
        Set<String> allowed = EstimateSnapshotScope.estimableKeys(formal);
        for (EstimateSnapshotVO snapshot : rows) {
            if (!tradeDate.equals(snapshot.getTradeDate())) {
                continue;
            }
            if (formal == null) {
                if (snapshot.getBatchId() != null) {
                    continue;
                }
            } else if (!java.util.Objects.equals(formal.getId(), snapshot.getBatchId())
                    || !allowed.contains(snapshot.getVarietyKey())) {
                continue;
            }
            // 本来就无法预估的基金不会有净值对照，等它只会让整封邮件发不出去
            if (!Boolean.TRUE.equals(snapshot.getEvaluable())
                    || EstimateSnapshotScope.alignmentIssue(snapshot, tradeDate) != null) {
                continue;
            }
            if (snapshot.getVarietyKey() == null || snapshot.getVarietyKey().isBlank()) {
                continue;
            }
            map.put(snapshot.getVarietyKey(), snapshot);
        }
        return map;
    }

    /**
     * 按业务主键批量取品种，用于拼未出净值的代码与名称
     *
     * @param varietyKeys 品种业务主键
     * @return 品种映射
     */
    private Map<String, VarietyVO> varietyMap(Set<String> varietyKeys) {
        Map<String, VarietyVO> map = new LinkedHashMap<>();
        if (varietyKeys.isEmpty()) {
            return map;
        }
        List<VarietyVO> varieties = varietyService.listVariety(new VarietyQueryRequest());
        for (VarietyVO variety : varieties) {
            if (varietyKeys.contains(variety.getVarietyKey())) {
                map.put(variety.getVarietyKey(), variety);
            }
        }
        return map;
    }

    /**
     * 取库内最新净值日期
     *
     * @param fundCode 6 位基金代码
     * @return 最新净值日期，无数据返回 null
     */
    private LocalDate latestNetWorthDate(String fundCode) {
        try {
            return fundNetWorthService.latestDate(fundCode);
        } catch (RuntimeException e) {
            log.warn("读取最新净值日期失败 code={}：{}", fundCode, e.getMessage());
            return null;
        }
    }
}
