package com.lilac.service.impl;

import com.lilac.adapter.model.FundNetWorthPoint;
import com.lilac.domain.dto.estimate.CalibrationRequest;
import com.lilac.domain.dto.estimate.EstimateErrorQueryRequest;
import com.lilac.domain.dto.estimate.EstimateErrorSaveRequest;
import com.lilac.domain.dto.variety.VarietyQueryRequest;
import com.lilac.domain.vo.CalibrationGapVO;
import com.lilac.domain.vo.CalibrationItemVO;
import com.lilac.domain.vo.CalibrationResultVO;
import com.lilac.domain.vo.EstimateBatchVO;
import com.lilac.domain.vo.EstimateErrorTrendVO;
import com.lilac.domain.vo.EstimateErrorVO;
import com.lilac.domain.vo.EstimateFormalBatchVO;
import com.lilac.domain.vo.EstimateSnapshotVO;
import com.lilac.domain.vo.GoldBetaRecordVO;
import com.lilac.domain.vo.VarietyVO;
import com.lilac.engine.CalibrationJudge;
import com.lilac.engine.ErrorHistoryCalculator;
import com.lilac.engine.EstimateThresholds;
import com.lilac.engine.TierResolver;
import com.lilac.engine.model.EstimateCalibrationVerdict;
import com.lilac.engine.model.EstimateHistoryStats;
import com.lilac.enums.EstimateBranch;
import com.lilac.enums.EstimateTier;
import com.lilac.enums.FundCategory;
import com.lilac.service.EstimateCalibrationService;
import com.lilac.service.EstimateErrorService;
import com.lilac.service.EstimateFormalBatchService;
import com.lilac.service.support.EstimateSnapshotScope;
import com.lilac.service.EstimateGoldBetaService;
import com.lilac.service.EstimateSnapshotService;
import com.lilac.service.FundNetWorthService;
import com.lilac.service.FundSnapshotService;
import com.lilac.service.VarietyService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 晚间校准业务实现，用当日实际净值反向检验白天预估，写误差历史并滚动判定档位
 */
@Slf4j
@Service
public class EstimateCalibrationServiceImpl implements EstimateCalibrationService {

    private static final int HISTORY_LOOKBACK_DAYS = 150;
    private static final int DEFAULT_TREND_DAYS = 30;
    private static final String SOURCE_FORMAL = "FORMAL_BATCH";
    private static final String SOURCE_LEGACY = "LEGACY_SNAPSHOT";

    @Resource
    private EstimateSnapshotService estimateSnapshotService;

    @Resource
    private EstimateFormalBatchService estimateFormalBatchService;

    @Resource
    private EstimateErrorService estimateErrorService;

    @Resource
    private EstimateGoldBetaService estimateGoldBetaService;

    @Resource
    private FundNetWorthService fundNetWorthService;

    @Resource
    private FundSnapshotService fundSnapshotService;

    @Resource
    private VarietyService varietyService;

    @Resource
    private CalibrationJudge calibrationJudge;

    @Resource
    private TierResolver tierResolver;

    @Resource
    private ErrorHistoryCalculator errorHistoryCalculator;

    @Resource
    private EstimateThresholds thresholds;

    @Resource
    private com.lilac.setting.SettingOverrideResolver settingOverrideResolver;

    /**
     * 执行某一交易日的晚间校准，同一交易日重复执行只覆盖不重复累计
     *
     * @param request 校准请求
     * @return 校准汇总
     */
    @Override
    public CalibrationResultVO calibrate(CalibrationRequest request) {
        CalibrationRequest query = request == null ? new CalibrationRequest() : request;
        LocalDate tradeDate = query.getTradeDate() == null ? LocalDate.now() : query.getTradeDate();
        EstimateFormalBatchVO formal = estimateFormalBatchService.find(tradeDate);
        List<EstimateSnapshotVO> dayRows = estimateSnapshotService.listByDate(tradeDate);
        Map<String, EstimateSnapshotVO> snapshots = new LinkedHashMap<>();
        List<CalibrationGapVO> gaps = new ArrayList<>();
        java.util.Set<String> gapSignatures = new java.util.HashSet<>();
        LinkedHashSet<String> requested = requestedKeys(query);
        LinkedHashSet<String> batchKeys = formal == null ? new LinkedHashSet<>() : batchKeys(formal);
        var estimableKeys = EstimateSnapshotScope.estimableKeys(formal);
        Map<String, String> invalidExpected = new LinkedHashMap<>();
        if (formal != null) {
            for (EstimateSnapshotVO row : estimateSnapshotService.listByBatch(formal.getId())) {
                boolean sameDate = tradeDate.equals(row.getTradeDate());
                boolean sameBatch = formal.getId() != null && formal.getId().equals(row.getBatchId());
                boolean expectedKey = row.getVarietyKey() != null && batchKeys.contains(row.getVarietyKey());
                if (sameDate && sameBatch && expectedKey) {
                    if (!snapshots.containsKey(row.getVarietyKey())) {
                        snapshots.put(row.getVarietyKey(), row);
                    } else {
                        String reason = "同批次同品种存在重复快照，保留首条并记录异常";
                        if (gapSignatures.add(row.getVarietyKey() + "|" + reason)) {
                            gaps.add(gapOfKey(row.getVarietyKey(), reason));
                        }
                    }
                    continue;
                }
                String reason = !sameDate || !sameBatch
                        ? "快照交易日或批次ID与正式批次不一致，已排除"
                        : !expectedKey ? "同批次快照多出名单外品种，已排除" : "快照无法归属正式名单";
                if (expectedKey && !snapshots.containsKey(row.getVarietyKey())) {
                    invalidExpected.putIfAbsent(row.getVarietyKey(), reason);
                } else if (gapSignatures.add(row.getVarietyKey() + "|" + reason)) {
                    gaps.add(gapOfKey(row.getVarietyKey(), reason));
                }
            }
            for (EstimateSnapshotVO row : dayRows) {
                if (formal.getId() != null && formal.getId().equals(row.getBatchId())) {
                    continue;
                }
                String reason = row.getBatchId() == null
                        ? "同日存在无批次旧版快照，不属于当前正式批次，已排除"
                        : "同日存在其他批次快照，批次ID=" + row.getBatchId() + "，与正式批次不一致，已排除";
                if (gapSignatures.add(row.getVarietyKey() + "|" + reason)) {
                    gaps.add(gapOfKey(row.getVarietyKey(), reason));
                }
            }
        } else {
            for (EstimateSnapshotVO row : dayRows) {
                if (row.getBatchId() != null) {
                    String reason = "快照标记批次ID=" + row.getBatchId()
                            + "，但该交易日无正式批次，关联缺失，请核查恢复结果；不按旧版路径校准";
                    if (gapSignatures.add(row.getVarietyKey() + "|" + reason)) {
                        gaps.add(gapOfKey(row.getVarietyKey(), reason));
                    }
                } else if (row.getVarietyKey() != null && tradeDate.equals(row.getTradeDate())) {
                    snapshots.put(row.getVarietyKey(), row);
                }
            }
        }
        LinkedHashSet<String> keys;
        if (formal != null && !requested.isEmpty()) {
            keys = new LinkedHashSet<>(requested);
            keys.retainAll(batchKeys);
            for (String key : requested) {
                if (!batchKeys.contains(key)) {
                    gaps.add(gapOfKey(key, "指定品种不在该正式批次名单中，未参与本次校准"));
                }
            }
        } else if (formal != null) {
            keys = batchKeys;
        } else {
            if (requested.isEmpty()) {
                keys = new LinkedHashSet<>(snapshots.keySet());
            } else {
                keys = new LinkedHashSet<>(requested);
                keys.retainAll(snapshots.keySet());
                for (String key : requested) {
                    if (!snapshots.containsKey(key)
                            && gaps.stream().noneMatch(gap -> key.equals(gap.getVarietyKey()))) {
                        gaps.add(gapOfKey(key, "指定品种的预估留存缺失或不在该交易日确认的旧版无批次留存名单中，未参与校准"));
                    }
                }
            }
        }
        List<VarietyVO> varieties = new ArrayList<>();
        Map<String, VarietyVO> varietyByKey = new LinkedHashMap<>();
        for (String key : keys) {
            VarietyVO variety = findVariety(key);
            if (variety != null) {
                varieties.add(variety);
                varietyByKey.put(key, variety);
            }
        }
        // 库内净值往往停在昨天的抓取时刻，不主动刷新会把「已公布但没抓」误报成「净值未公布」
        boolean previewOnly = Boolean.TRUE.equals(query.getPreviewOnly());
        List<VarietyVO> refreshable = varieties.stream().filter(variety -> {
            EstimateSnapshotVO snapshot = snapshots.get(variety.getVarietyKey());
            return snapshot != null && !Boolean.FALSE.equals(snapshot.getEvaluable())
                    && (formal == null || estimableKeys.contains(variety.getVarietyKey()))
                    && EstimateSnapshotScope.alignmentIssue(snapshot, tradeDate) == null;
        }).toList();
        int refreshed = previewOnly ? 0 : refreshNetWorths(refreshable);
        List<CalibrationItemVO> items = new ArrayList<>();
        int written = 0;
        for (String key : keys) {
            VarietyVO variety = varietyByKey.get(key);
            if (variety == null) {
                gaps.add(gapOfKey(key, "该基金已从品种表移除，正式批次留存不能静默丢弃"));
                continue;
            }
            EstimateSnapshotVO snapshot = snapshots.get(key);
            if (snapshot == null) {
                String invalidReason = invalidExpected.get(key);
                gaps.add(gap(variety, invalidReason == null ? "正式批次逐只预估留存缺失，无法核对" : invalidReason));
                continue;
            }
            if (Boolean.FALSE.equals(snapshot.getEvaluable()) || (formal != null && !estimableKeys.contains(key))) {
                String reason = snapshot.getUnavailableReason() == null ? "" : "：" + snapshot.getUnavailableReason();
                gaps.add(gap(variety, "正式批次当时不可预估" + reason));
                continue;
            }
            String misaligned = EstimateSnapshotScope.alignmentIssue(snapshot, tradeDate);
            if (misaligned != null) {
                // 留存写于交易日之后，说明预估用的行情与当日净值不对应，宁可报缺口也不产出假误差
                gaps.add(gap(variety, misaligned));
                continue;
            }
            BigDecimal actual = actualChange(variety.getVarietyCode(), tradeDate);
            if (actual == null) {
                gaps.add(gap(variety, gapReasonOf(variety.getVarietyCode(), tradeDate, previewOnly)));
                continue;
            }
            CalibrationItemVO item = calibrateOne(variety, snapshot, actual);
            if (item == null) {
                gaps.add(gap(variety, "当时未给出任何可对照输出，不参与误差统计"));
                continue;
            }
            item.setEstimateSource(formal == null ? SOURCE_LEGACY : SOURCE_FORMAL);
            item.setBatchId(snapshot.getBatchId());
            item.setSnapshotId(snapshot.getId());
            if (formal == null) {
                item.getRemarks().add("旧版无批次预估留存，按历史复盘路径核对，来源不可追溯");
            }
            // 先把滚动档位定下来再落库，误差表里的档位才是校准后的结论
            fillRolling(item, variety.getVarietyKey(), tradeDate);
            if (!previewOnly) {
                if (estimateErrorService.saveEstimateError(errorRequest(item))) {
                    written++;
                }
                recordGoldBeta(variety, snapshot, tradeDate);
            }
            items.add(item);
        }
        items.sort((left, right) -> Boolean.compare(Boolean.TRUE.equals(right.getOverThreshold()),
                Boolean.TRUE.equals(left.getOverThreshold())));
        CalibrationResultVO result = new CalibrationResultVO();
        result.setTradeDate(tradeDate);
        result.setItems(items);
        result.setOverThresholdItems(items.stream()
                .filter(item -> Boolean.TRUE.equals(item.getOverThreshold())).toList());
        result.setSuspensionHints(items.stream()
                .filter(item -> Boolean.TRUE.equals(item.getSuggestSuspend())).toList());
        result.setGaps(gaps);
        result.setCalibratedCount(items.size());
        result.setOverThresholdCount(result.getOverThresholdItems().size());
        result.setGapCount(gaps.size());
        result.setWrittenCount(written);
        if (!gaps.isEmpty()) {
            result.setNotice("有 " + gaps.size() + " 只未能校准，已逐只说明原因，未参与误差统计");
        } else if (items.isEmpty()) {
            result.setNotice("本次没有可校准的基金：当日没有可归属的预估留存");
        }
        result.setNetWorthRefreshed(refreshed);
        log.info("晚间校准完成 日期={} 已校准 {} 只 超阈值 {} 只 未校准 {} 只 刷新净值 {} 只",
                tradeDate, items.size(), result.getOverThresholdCount(), gaps.size(), refreshed);
        return result;
    }

    /**
     * 校准前主动刷新各基金当日净值，让「未公布」与「没抓到」能被区分开
     *
     * @param varieties 待校准品种
     * @return 成功刷新的只数
     */
    private int refreshNetWorths(List<VarietyVO> varieties) {
        int refreshed = 0;
        for (VarietyVO variety : varieties) {
            if (variety.getVarietyCode() == null || variety.getVarietyCode().isBlank()) {
                continue;
            }
            try {
                if (fundSnapshotService.refreshNetWorth(variety.getVarietyCode()) >= 0) {
                    refreshed++;
                }
            } catch (RuntimeException e) {
                // 单只刷新失败不阻断校准，缺口原因里会写明仍取不到
                log.warn("校准前刷新净值失败 code={}：{}", variety.getVarietyCode(), e.getMessage());
            }
        }
        return refreshed;
    }

    /**
     * 拼「当日净值取不到」的具体原因，区分上游尚未公布与刷新后仍未落库
     *
     * @param fundCode  6 位基金代码
     * @param tradeDate 待校准交易日
     * @return 原因文字
     */
    private String gapReasonOf(String fundCode, LocalDate tradeDate, boolean previewOnly) {
        LocalDate latest = latestNetWorthDate(fundCode);
        if (latest == null) {
            return "该基金没有任何净值记录，请先到持仓总览刷新一次净值";
        }
        if (latest.equals(tradeDate)) {
            return "当日净值已入库但缺涨跌幅字段，无法计算实际涨跌，请稍后重跑";
        }
        if (previewOnly) {
            return "本地缺少该交易日净值（库里最新为 " + latest + "），历史正文保留缺口";
        }
        return "当日净值未公布（库里最新为 " + latest + "），已尝试主动刷新仍未取到；"
                + "上游公布后重跑校准即可自动补上";
    }

    /**
     * 查询单只基金的误差趋势，供复盘页与停用判断
     *
     * @param varietyKey 品种业务主键
     * @param days       回溯自然日数
     * @return 误差趋势
     */
    @Override
    public EstimateErrorTrendVO trend(String varietyKey, int days) {
        int span = days <= 0 ? DEFAULT_TREND_DAYS : days;
        LocalDate end = LocalDate.now();
        EstimateErrorQueryRequest query = new EstimateErrorQueryRequest();
        query.setVarietyKey(varietyKey);
        query.setStartDate(end.minusDays(span));
        query.setEndDate(end);
        List<EstimateErrorVO> series = estimateErrorService.listEstimateError(query);
        VarietyVO variety = findVariety(varietyKey);
        FundCategory category = variety == null ? FundCategory.UNKNOWN : variety.getCategory();
        EstimateHistoryStats stats = summarize(series);
        EstimateErrorTrendVO trend = new EstimateErrorTrendVO();
        trend.setVarietyKey(varietyKey);
        trend.setVarietyCode(variety == null ? null : variety.getVarietyCode());
        trend.setVarietyName(variety == null ? null : variety.getVarietyName());
        trend.setCategory(category);
        trend.setCategoryLabel(category == null ? null : category.getLabel());
        trend.setSampleCount(stats.getSampleCount());
        trend.setMedianAbsError(stats.getMedianAbsError());
        trend.setMae(stats.getMae());
        trend.setDirectionAccuracy(stats.getDirectionAccuracy());
        trend.setIntervalCoverage(stats.getIntervalCoverage());
        trend.setRollingTier(tierResolver.resolve(category, stats, stats, previousTier(series), thresholds));
        trend.setLatestTradeDate(series.isEmpty() ? null : series.get(series.size() - 1).getTradeDate());
        trend.setConsecutiveOverCount(consecutiveOver(series));
        trend.setSuggestSuspend(trend.getConsecutiveOverCount() >= thresholds.getSuspendConsecutiveDays());
        trend.setSeries(series);
        return trend;
    }

    /**
     * 列出需要提示「建议停用该基金预估」的基金
     *
     * @param tradeDate 判定日
     * @return 建议停用清单
     */
    @Override
    public List<EstimateErrorTrendVO> suspensionHints(LocalDate tradeDate) {
        LocalDate end = tradeDate == null ? LocalDate.now() : tradeDate;
        EstimateErrorQueryRequest query = new EstimateErrorQueryRequest();
        query.setStartDate(end.minusDays(DEFAULT_TREND_DAYS));
        query.setEndDate(end);
        Map<String, Integer> consecutive = new LinkedHashMap<>();
        for (EstimateErrorVO row : estimateErrorService.listEstimateError(query)) {
            consecutive.merge(row.getVarietyKey(), Boolean.TRUE.equals(row.getOverThreshold()) ? 1 : 0,
                    (left, right) -> right == 0 ? 0 : left + 1);
        }
        List<EstimateErrorTrendVO> hints = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : consecutive.entrySet()) {
            if (entry.getValue() >= thresholds.getSuspendConsecutiveDays()) {
                hints.add(trend(entry.getKey(), DEFAULT_TREND_DAYS));
            }
        }
        return hints;
    }

    /**
     * 校准单只基金，返回 null 表示这一只没有可对照的输出
     *
     * @param variety  品种
     * @param snapshot 当日预估留存
     * @param actual   当日实际涨跌幅
     * @return 校准条目
     */
    private CalibrationItemVO calibrateOne(VarietyVO variety, EstimateSnapshotVO snapshot, BigDecimal actual) {
        FundCategory category = snapshot.getCategory() == null ? variety.getCategory() : snapshot.getCategory();
        if (snapshot.getEstimatedChange() == null && snapshot.getDirection() == null) {
            return null;
        }
        EstimateCalibrationVerdict verdict = calibrationJudge.judge(category, snapshot.getDirection(),
                snapshot.getEstimatedChange(), snapshot.getCenterChange(), actual,
                snapshot.getIntervalLow(), snapshot.getIntervalHigh(),
                settingOverrideResolver.effective(thresholds));
        CalibrationItemVO item = new CalibrationItemVO();
        item.setVarietyKey(variety.getVarietyKey());
        item.setVarietyCode(variety.getVarietyCode());
        item.setVarietyName(variety.getVarietyName());
        item.setCategory(category);
        item.setCategoryLabel(category == null ? null : category.getLabel());
        item.setTradeDate(snapshot.getTradeDate());
        item.setOutputTier(snapshot.getOutputTier());
        item.setEstimatedChange(verdict.getEstimatedChange());
        item.setActualChange(verdict.getActualChange());
        item.setErrorValue(verdict.getErrorValue());
        item.setThresholdValue(verdict.getThresholdValue());
        item.setOverThreshold(verdict.getOverThreshold());
        item.setDirectionHit(verdict.getDirectionHit());
        item.setInInterval(verdict.getInInterval());
        item.setCenterChange(verdict.getCenterChange());
        item.setIntervalLow(snapshot.getIntervalLow());
        item.setIntervalHigh(snapshot.getIntervalHigh());
        item.setIntervalWidth(verdict.getIntervalWidth());
        item.setHoldingCutoffDate(snapshot.getHoldingCutoffDate());
        item.setHoldingDisclosureDate(snapshot.getHoldingDisclosureDate());
        item.setBeta(snapshot.getBeta());
        item.setRho(snapshot.getRho());
        item.setResidualP90(snapshot.getResidualP90());
        item.setRemarks(remarksOf(item, category));
        return item;
    }

    /**
     * 拼装本条的说明文字，混合型与超阈值两种情形必须同屏说清
     *
     * @param item     校准条目
     * @param category 基金类型
     * @return 说明列表
     */
    private List<String> remarksOf(CalibrationItemVO item, FundCategory category) {
        List<String> remarks = new ArrayList<>();
        if (category == FundCategory.MIXED) {
            remarks.add("混合型不参与点估计阈值判定，改为对照方向命中与区间覆盖");
        }
        if (category == FundCategory.BOND) {
            remarks.add("债券型使用独立阈值 " + plain(item.getThresholdValue()) + "，不套用 0.3");
        }
        if (Boolean.TRUE.equals(item.getOverThreshold())) {
            remarks.add("本期误差超过阈值，该基金预估值后续是否采信需人工判断");
        }
        return remarks;
    }

    /**
     * 把今天这条记录并入滚动窗口，判定档位与连续超阈值期数
     *
     * @param item       校准条目
     * @param varietyKey 品种业务主键
     * @param tradeDate  校准交易日
     */
    private void fillRolling(CalibrationItemVO item, String varietyKey, LocalDate tradeDate) {
        List<EstimateErrorVO> history = loadHistory(varietyKey, tradeDate);
        history.add(currentRow(item));
        EstimateHistoryStats stats = summarize(history);
        EstimateTier tier = tierResolver.resolve(item.getCategory(), stats, stats, previousTier(history),
                thresholds);
        item.setRollingTier(tier);
        item.setMedianAbsError(stats.getMedianAbsError());
        item.setDirectionAccuracy(stats.getDirectionAccuracy());
        item.setIntervalCoverage(stats.getIntervalCoverage());
        item.setConsecutiveOverCount(consecutiveOver(history));
        item.setSuggestSuspend(item.getConsecutiveOverCount() >= thresholds.getSuspendConsecutiveDays());
        if (Boolean.TRUE.equals(item.getSuggestSuspend())) {
            item.getRemarks().add("连续 " + item.getConsecutiveOverCount() + " 期超阈值，建议停用该基金的预估");
        }
        if (tier == EstimateTier.C && item.getCategory() == FundCategory.MIXED) {
            // PRD 第 9 节：混合型连续多期方向准确率不达标时降级为无法预估
            item.getRemarks().add("滚动窗口方向准确率或区间覆盖率不达标，已降级为无法预估");
        }
    }

    /**
     * 把当前条目拼成一条误差记录，供滚动窗口在落库前即可参与统计
     *
     * @param item 校准条目
     * @return 误差记录
     */
    private EstimateErrorVO currentRow(CalibrationItemVO item) {
        EstimateErrorVO row = new EstimateErrorVO();
        row.setVarietyKey(item.getVarietyKey());
        row.setTradeDate(item.getTradeDate());
        row.setEstimatedChange(item.getEstimatedChange());
        row.setActualChange(item.getActualChange());
        row.setOverThreshold(item.getOverThreshold());
        row.setDirectionHit(item.getDirectionHit());
        row.setInInterval(item.getInInterval());
        row.setCenterChange(item.getCenterChange());
        row.setIntervalWidth(item.getIntervalWidth());
        return row;
    }

    /**
     * 记录黄金 β，供 ISSUE-007 的 β+AR(1) 估计复用与交叉校验
     *
     * @param variety   品种
     * @param snapshot  当日预估留存
     * @param tradeDate 校准交易日
     */
    private void recordGoldBeta(VarietyVO variety, EstimateSnapshotVO snapshot, LocalDate tradeDate) {
        if (variety.getCategory() != FundCategory.GOLD || snapshot.getBeta() == null) {
            return;
        }
        GoldBetaRecordVO record = new GoldBetaRecordVO();
        record.setVarietyKey(variety.getVarietyKey());
        record.setTradeDate(tradeDate);
        record.setBeta(snapshot.getBeta());
        record.setRho(snapshot.getRho());
        record.setResidualP90(snapshot.getResidualP90());
        record.setFallback(snapshot.getBeta().compareTo(BigDecimal.ONE) == 0);
        estimateGoldBetaService.save(record);
    }

    /**
     * 取当日实际净值涨跌幅，取不到返回 null
     *
     * @param fundCode  6 位基金代码
     * @param tradeDate 交易日
     * @return 实际涨跌幅，百分点
     */
    private BigDecimal actualChange(String fundCode, LocalDate tradeDate) {
        List<FundNetWorthPoint> points = fundNetWorthService.listRange(fundCode,
                tradeDate.minusDays(thresholds.getActualLookbackDays()), tradeDate);
        return points.stream()
                .filter(point -> tradeDate.equals(point.getNetWorthDate()))
                .map(FundNetWorthPoint::getEquityReturn)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /**
     * 取库内最新净值日期，用于说明净值为何还没公布
     *
     * @param fundCode 6 位基金代码
     * @return 最新净值日期，无数据返回 null
     */
    private LocalDate latestNetWorthDate(String fundCode) {
        return fundNetWorthService.latestDate(fundCode);
    }

    /**
     * 取显式指定的校准品种主键
     *
     * @param request 校准请求
     * @return 去重后的主键
     */
    private LinkedHashSet<String> requestedKeys(CalibrationRequest request) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        if (request.getVarietyKeys() != null && !request.getVarietyKeys().isEmpty()) {
            request.getVarietyKeys().stream()
                    .filter(key -> key != null && !key.isBlank())
                    .map(String::trim)
                    .forEach(keys::add);
        }
        return keys;
    }

    /**
     * 取正式批次固定的全部基金名单，含当时不可预估项
     *
     * @param formal 正式批次
     * @return 批次名单
     */
    private LinkedHashSet<String> batchKeys(EstimateFormalBatchVO formal) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        EstimateBatchVO estimate = formal == null ? null : formal.getEstimate();
        if (estimate == null) {
            return keys;
        }
        if (estimate.getItems() != null) {
            estimate.getItems().stream().map(com.lilac.domain.vo.EstimateVO::getVarietyKey)
                    .filter(key -> key != null && !key.isBlank()).forEach(keys::add);
        }
        if (estimate.getUnavailableItems() != null) {
            estimate.getUnavailableItems().stream().map(com.lilac.domain.vo.EstimateVO::getVarietyKey)
                    .filter(key -> key != null && !key.isBlank()).forEach(keys::add);
        }
        return keys;
    }

    /**
     * 按业务主键构造缺口说明，品种已移除时仍保留可读代码
     *
     * @param varietyKey 品种业务主键
     * @param reason     缺口原因
     * @return 缺口
     */
    private CalibrationGapVO gapOfKey(String varietyKey, String reason) {
        CalibrationGapVO gap = new CalibrationGapVO();
        gap.setVarietyKey(varietyKey);
        int split = varietyKey == null ? -1 : varietyKey.indexOf(':');
        gap.setVarietyCode(split >= 0 ? varietyKey.substring(split + 1) : varietyKey);
        gap.setVarietyName(varietyKey);
        gap.setReason(reason);
        return gap;
    }

    /**
     * 按业务主键查品种
     *
     * @param varietyKey 品种业务主键
     * @return 品种，未找到返回 null
     */
    private VarietyVO findVariety(String varietyKey) {
        VarietyQueryRequest query = new VarietyQueryRequest();
        query.setVarietyKey(varietyKey);
        List<VarietyVO> found = varietyService.listVariety(query);
        return found.isEmpty() ? null : found.get(0);
    }

    /**
     * 取滚动窗口内的误差历史，只算校准日之前
     *
     * @param varietyKey 品种业务主键
     * @param tradeDate  校准交易日
     * @return 误差记录，按交易日升序
     */
    private List<EstimateErrorVO> loadHistory(String varietyKey, LocalDate tradeDate) {
        EstimateErrorQueryRequest query = new EstimateErrorQueryRequest();
        query.setVarietyKey(varietyKey);
        query.setStartDate(tradeDate.minusDays(HISTORY_LOOKBACK_DAYS));
        query.setEndDate(tradeDate.minusDays(1));
        return new ArrayList<>(estimateErrorService.listEstimateError(query));
    }

    /**
     * 按长窗口统计误差
     *
     * @param history 误差记录
     * @return 统计结果
     */
    private EstimateHistoryStats summarize(List<EstimateErrorVO> history) {
        return errorHistoryCalculator.summarize(history, thresholds.getHistoryWindow(),
                thresholds.getSigmaFactor());
    }

    /**
     * 取最近一次记录的档位
     *
     * @param history 误差记录
     * @return 档位，无记录返回 null
     */
    private EstimateTier previousTier(List<EstimateErrorVO> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        String tier = history.get(history.size() - 1).getOutputTier();
        if (tier == null || tier.isBlank()) {
            return null;
        }
        try {
            return EstimateTier.valueOf(tier.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * 统计从最后一天往前连续超阈值的期数
     *
     * @param history 误差记录，按交易日升序
     * @return 连续期数
     */
    private int consecutiveOver(List<EstimateErrorVO> history) {
        int count = 0;
        for (int i = history.size() - 1; i >= 0; i--) {
            if (!Boolean.TRUE.equals(history.get(i).getOverThreshold())) {
                break;
            }
            count++;
        }
        return count;
    }

    /**
     * 把误差记录转保存请求
     *
     * @param item 校准条目
     * @return 保存请求
     */
    private EstimateErrorSaveRequest errorRequest(CalibrationItemVO item) {
        EstimateErrorSaveRequest request = new EstimateErrorSaveRequest();
        request.setVarietyKey(item.getVarietyKey());
        request.setTradeDate(item.getTradeDate());
        request.setEstimatedChange(item.getEstimatedChange());
        request.setActualChange(item.getActualChange());
        request.setErrorValue(item.getErrorValue());
        request.setOverThreshold(item.getOverThreshold());
        request.setThresholdValue(item.getThresholdValue());
        request.setDirectionHit(item.getDirectionHit());
        request.setInInterval(item.getInInterval());
        request.setCenterChange(item.getCenterChange());
        request.setIntervalWidth(item.getIntervalWidth());
        request.setHoldingCutoffDate(item.getHoldingCutoffDate());
        request.setHoldingDisclosureDate(item.getHoldingDisclosureDate());
        request.setOutputTier(item.getRollingTier() == null ? null : item.getRollingTier().name());
        request.setEstimateSource(item.getEstimateSource());
        request.setBatchId(item.getBatchId());
        request.setSnapshotId(item.getSnapshotId());
        return request;
    }

    /**
     * 拼装未校准条目
     *
     * @param variety 品种
     * @param reason  原因
     * @return 未校准条目
     */
    private CalibrationGapVO gap(VarietyVO variety, String reason) {
        CalibrationGapVO gap = new CalibrationGapVO();
        gap.setVarietyKey(variety.getVarietyKey());
        gap.setVarietyCode(variety.getVarietyCode());
        gap.setVarietyName(variety.getVarietyName());
        gap.setReason(reason);
        return gap;
    }

    /**
     * 去掉多余尾零便于文案展示
     *
     * @param value 数值
     * @return 文本
     */
    private String plain(BigDecimal value) {
        return value == null ? "—" : value.stripTrailingZeros().toPlainString();
    }
}
