package com.lilac.service.impl;

import com.lilac.adapter.model.FundNetWorthPoint;
import com.lilac.domain.entity.FundNetWorth;
import com.lilac.mapper.FundNetWorthMapper;
import com.lilac.service.FundNetWorthService;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLIntegrityConstraintViolationException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基金历史净值业务实现，只写库内最大净值日期之后的新点，写库对重复日期幂等
 */
@Slf4j
@Service
public class FundNetWorthServiceImpl implements FundNetWorthService {

    private static final int BATCH_SIZE = 1000;
    private static final String DUPLICATE_ENTRY = "Duplicate entry";

    /**
     * 按基金代码分段加锁，同一只基金的「查已有日期 + 插入」串行，避免并发撞唯一索引
     */
    private static final int LOCK_STRIPES = 64;

    private final Object[] codeLocks = new Object[LOCK_STRIPES];

    /**
     * 初始化分段锁
     */
    public FundNetWorthServiceImpl() {
        for (int i = 0; i < LOCK_STRIPES; i++) {
            codeLocks[i] = new Object();
        }
    }

    @Resource
    private FundNetWorthMapper fundNetWorthMapper;

    @Resource
    private TransactionTemplate transactionTemplate;

    /**
     * 增量写入净值，只保留库内最大日期之后的新点，首次为全量、之后每日一条
     *
     * @param fundCode 6 位基金代码
     * @param points   净值序列
     * @return 实际新增行数
     */
    @Override
    public int saveIncremental(String fundCode, List<FundNetWorthPoint> points) {
        if (points == null || points.isEmpty()) {
            return 0;
        }
        // 盘中采样、持仓页刷新与晚间校准会同时抓同一只基金，必须按代码串行
        synchronized (lockOf(fundCode)) {
            return saveLocked(fundCode, points);
        }
    }

    /**
     * 取该基金代码对应的锁对象，代码按哈希落到固定分段
     *
     * @param fundCode 6 位基金代码
     * @return 锁对象
     */
    private Object lockOf(String fundCode) {
        int hash = fundCode == null ? 0 : Math.abs(fundCode.hashCode());
        return codeLocks[hash % LOCK_STRIPES];
    }

    /**
     * 在已持锁的前提下完成去重、回填与写入
     *
     * @param fundCode 6 位基金代码
     * @param points   净值序列
     * @return 实际写入行数
     */
    private int saveLocked(String fundCode, List<FundNetWorthPoint> points) {
        List<FundNetWorthPoint> distinct = distinctByDate(points);
        backfillAccumulated(fundCode, distinct);
        List<FundNetWorth> rows = collectNewRows(fundCode, distinct);
        if (rows.isEmpty()) {
            log.info("净值无需新增 code={}", fundCode);
            return 0;
        }
        int added;
        try {
            added = writeBatch(fundCode, rows);
        } catch (RuntimeException e) {
            if (!isDuplicateEntry(e)) {
                throw e;
            }
            // 跨进程并发（多实例部署）锁挡不住，退回逐条判定插入还是更新，结果仍然收敛
            log.warn("净值批量写入撞唯一索引，回滚后改为逐条写入 code={}：{}", fundCode, e.getMessage());
            added = writeOneByOne(fundCode, rows);
        }
        log.info("净值落库完成 code={} 候选 {} 条 写入 {} 条", fundCode, rows.size(), added);
        return added;
    }

    /**
     * 同一日期只留一条，上游偶发同日两条（净值更正重复下发）时以靠后的为准
     *
     * @param points 净值序列
     * @return 去重后按日期升序的序列
     */
    private List<FundNetWorthPoint> distinctByDate(List<FundNetWorthPoint> points) {
        Map<LocalDate, FundNetWorthPoint> byDate = new LinkedHashMap<>(points.size());
        for (FundNetWorthPoint point : points) {
            if (point == null || point.getNetWorthDate() == null) {
                continue;
            }
            byDate.put(point.getNetWorthDate(), point);
        }
        List<FundNetWorthPoint> distinct = new ArrayList<>(byDate.values());
        distinct.sort(Comparator.comparing(FundNetWorthPoint::getNetWorthDate));
        return distinct;
    }

    /**
     * 给库里已有但缺累计净值的行补上，否则历史行永远拿不到分红数据
     *
     * @param fundCode 6 位基金代码
     * @param points   上游净值序列
     */
    private void backfillAccumulated(String fundCode, List<FundNetWorthPoint> points) {
        List<FundNetWorthPoint> withAccumulated = points.stream()
                .filter(point -> point.getAccumulatedNetWorth() != null)
                .toList();
        if (withAccumulated.isEmpty() || !hasAccumulatedGap(fundCode)) {
            return;
        }
        // 一次取回该基金全部已有行的日期与累计净值，避免逐点查库
        Map<LocalDate, Long> existingIds = new LinkedHashMap<>();
        fundNetWorthMapper.selectListByQuery(QueryWrapper.create()
                        .select(FundNetWorth::getId, FundNetWorth::getNetWorthDate,
                                FundNetWorth::getAccumulatedNetWorth)
                        .eq(FundNetWorth::getFundCode, fundCode))
                .forEach(row -> existingIds.put(row.getNetWorthDate(), row.getId()));
        int backfilled = 0;
        for (FundNetWorthPoint point : withAccumulated) {
            Long id = existingIds.get(point.getNetWorthDate());
            if (id == null) {
                continue;
            }
            FundNetWorth update = new FundNetWorth();
            update.setId(id);
            update.setAccumulatedNetWorth(point.getAccumulatedNetWorth());
            fundNetWorthMapper.update(update);
            backfilled++;
        }
        if (backfilled > 0) {
            log.info("累计净值回填完成 code={} 补 {} 条", fundCode, backfilled);
        }
    }

    /**
     * 判断该基金是否还有缺累计净值的行，没有就跳过回填
     *
     * @param fundCode 6 位基金代码
     * @return 存在缺口返回 true
     */
    private boolean hasAccumulatedGap(String fundCode) {
        return fundNetWorthMapper.selectCountByQuery(QueryWrapper.create()
                .eq(FundNetWorth::getFundCode, fundCode)
                .isNull(FundNetWorth::getAccumulatedNetWorth)) > 0;
    }

    /**
     * 按区间查询净值，条件为空不参与过滤
     *
     * @param fundCode 6 位基金代码
     * @param start    起始日期，可为 null
     * @param end      结束日期，可为 null
     * @return 净值序列
     */
    @Override
    public List<FundNetWorthPoint> listRange(String fundCode, LocalDate start, LocalDate end) {
        List<FundNetWorth> rows = fundNetWorthMapper.selectListByQuery(QueryWrapper.create()
                .eq(FundNetWorth::getFundCode, fundCode)
                .ge(FundNetWorth::getNetWorthDate, start, start != null)
                .le(FundNetWorth::getNetWorthDate, end, end != null)
                .orderBy(FundNetWorth::getNetWorthDate, true));
        return rows.stream()
                .map(row -> new FundNetWorthPoint(row.getNetWorthDate(), row.getUnitNetWorth(),
                        row.getEquityReturn(), row.getAccumulatedNetWorth()))
                .toList();
    }

    /**
     * 取库内最大净值日期，走唯一索引的倒序扫描
     *
     * @param fundCode 6 位基金代码
     * @return 最新日期，无数据返回 null
     */
    @Override
    public LocalDate latestDate(String fundCode) {
        FundNetWorth latest = fundNetWorthMapper.selectOneByQuery(QueryWrapper.create()
                .select(FundNetWorth::getNetWorthDate)
                .eq(FundNetWorth::getFundCode, fundCode)
                .orderBy(FundNetWorth::getNetWorthDate, false)
                .limit(1));
        return latest == null ? null : latest.getNetWorthDate();
    }

    /**
     * 查询某只基金在库内的最早净值日期
     *
     * @param fundCode 6 位基金代码
     * @return 最早净值日期，无数据返回 null
     */
    @Override
    public LocalDate earliestDate(String fundCode) {
        FundNetWorth earliest = fundNetWorthMapper.selectOneByQuery(QueryWrapper.create()
                .select(FundNetWorth::getNetWorthDate)
                .eq(FundNetWorth::getFundCode, fundCode)
                .orderBy(FundNetWorth::getNetWorthDate, true)
                .limit(1));
        return earliest == null ? null : earliest.getNetWorthDate();
    }

    /**
     * 挑出库内尚不存在的净值点，已存在的日期按原值保留
     *
     * @param fundCode 6 位基金代码
     * @param points   净值序列
     * @return 待插入行
     */
    private List<FundNetWorth> collectNewRows(String fundCode, List<FundNetWorthPoint> points) {
        LocalDate latest = latestDate(fundCode);
        return points.stream()
                .filter(point -> latest == null || point.getNetWorthDate().isAfter(latest))
                .map(point -> toEntity(fundCode, point))
                .toList();
    }

    /**
     * 事务内按区间复核已有日期后批量插入，整体成功或整体回滚
     *
     * @param fundCode 6 位基金代码
     * @param rows     待插入行，按日期升序
     * @return 实际插入行数
     */
    private int writeBatch(String fundCode, List<FundNetWorth> rows) {
        Integer written = transactionTemplate.execute(status -> {
            // 事务内重查一次已有日期，堵住收集阶段与写入阶段之间的并发缝隙
            Map<LocalDate, Long> existing = existingIds(fundCode,
                    rows.get(0).getNetWorthDate(), rows.get(rows.size() - 1).getNetWorthDate());
            List<FundNetWorth> pending = rows.stream()
                    .filter(row -> !existing.containsKey(row.getNetWorthDate()))
                    .toList();
            for (int from = 0; from < pending.size(); from += BATCH_SIZE) {
                fundNetWorthMapper.insertBatchSelective(
                        pending.subList(from, Math.min(from + BATCH_SIZE, pending.size())));
            }
            return pending.size();
        });
        return written == null ? 0 : written;
    }

    /**
     * 逐条写入，日期已存在就更新、不存在就插入，供撞唯一索引后兜底
     *
     * @param fundCode 6 位基金代码
     * @param rows     待写入行，按日期升序
     * @return 实际写入行数
     */
    private int writeOneByOne(String fundCode, List<FundNetWorth> rows) {
        Integer written = transactionTemplate.execute(status -> {
            Map<LocalDate, Long> existing = existingIds(fundCode,
                    rows.get(0).getNetWorthDate(), rows.get(rows.size() - 1).getNetWorthDate());
            int count = 0;
            for (FundNetWorth row : rows) {
                Long id = existing.get(row.getNetWorthDate());
                if (id == null) {
                    count += fundNetWorthMapper.insertSelective(row);
                    continue;
                }
                row.setId(id);
                count += fundNetWorthMapper.update(row);
            }
            return count;
        });
        return written == null ? 0 : written;
    }

    /**
     * 取指定日期区间内已入库的日期与主键，区间只覆盖本次待写范围
     *
     * @param fundCode 6 位基金代码
     * @param from     起始日期，含
     * @param to       截止日期，含
     * @return 日期到主键的映射
     */
    private Map<LocalDate, Long> existingIds(String fundCode, LocalDate from, LocalDate to) {
        Map<LocalDate, Long> ids = new LinkedHashMap<>();
        fundNetWorthMapper.selectListByQuery(QueryWrapper.create()
                        .select(FundNetWorth::getId, FundNetWorth::getNetWorthDate)
                        .eq(FundNetWorth::getFundCode, fundCode)
                        .ge(FundNetWorth::getNetWorthDate, from)
                        .le(FundNetWorth::getNetWorthDate, to))
                .forEach(row -> ids.put(row.getNetWorthDate(), row.getId()));
        return ids;
    }

    /**
     * 判断异常链里是否为唯一索引冲突，只有它才值得降级重写
     *
     * @param e 异常
     * @return 重复键返回 true
     */
    private boolean isDuplicateEntry(Throwable e) {
        Throwable current = e;
        while (current != null) {
            if (current instanceof SQLIntegrityConstraintViolationException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.contains(DUPLICATE_ENTRY)) {
                return true;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return false;
    }

    /**
     * 净值点转实体
     *
     * @param fundCode 6 位基金代码
     * @param point    净值点
     * @return 实体
     */
    private FundNetWorth toEntity(String fundCode, FundNetWorthPoint point) {
        FundNetWorth entity = new FundNetWorth();
        entity.setFundCode(fundCode);
        entity.setNetWorthDate(point.getNetWorthDate());
        entity.setUnitNetWorth(point.getUnitNetWorth());
        entity.setEquityReturn(point.getEquityReturn());
        entity.setAccumulatedNetWorth(point.getAccumulatedNetWorth());
        return entity;
    }
}
