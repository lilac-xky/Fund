package com.lilac.domain.holding;

import cn.hutool.core.bean.BeanUtil;
import com.lilac.adapter.model.FundNetWorthPoint;
import com.lilac.adapter.model.MarketQuote;
import com.lilac.adapter.quote.MarketQuoteAdapter;
import com.lilac.config.FundClock;
import com.lilac.domain.dto.holding.HoldingChangeQueryRequest;
import com.lilac.domain.entity.Holding;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.ledger.HoldingChangeClassifier;
import com.lilac.domain.vo.HoldingBatchVO;
import com.lilac.domain.vo.HoldingChangeVO;
import com.lilac.domain.vo.HoldingDividendVO;
import com.lilac.domain.vo.HoldingOverviewVO;
import com.lilac.domain.vo.HoldingSummaryVO;
import com.lilac.domain.vo.HoldingVarietyVO;
import com.lilac.engine.DividendCalculator;
import com.lilac.enums.DividendMethod;
import com.lilac.enums.FundCategory;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingStatus;
import com.lilac.enums.VarietyType;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.HoldingMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundNetWorthService;
import com.lilac.task.TradingDayCalendar;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 持仓查询与总览装配，负责市值、分红、清仓列表和变动历史的只读视图
 */
@Slf4j
@Component
public class HoldingPortfolioQuery {

    private static final int DEFAULT_CHANGE_LIMIT = 100;
    private static final int NET_WORTH_LOOKBACK_DAYS = 30;
    private static final int MONEY_SCALE = 2;
    private static final int PRICE_SCALE = 4;
    private static final int RATE_SCALE = 2;
    private static final LocalTime NET_WORTH_EXPECTED_TIME = LocalTime.of(20, 0);

    @Resource
    private HoldingMapper holdingMapper;

    @Resource
    private HoldingChangeMapper holdingChangeMapper;

    @Resource
    private VarietyMapper varietyMapper;

    @Resource
    private FundNetWorthService fundNetWorthService;

    @Resource
    private MarketQuoteAdapter marketQuoteAdapter;

    @Resource
    private DividendCalculator dividendCalculator;

    @Resource
    private HoldingChangeClassifier changeClassifier;

    @Resource
    private FundClock fundClock;

    @Resource
    private TradingDayCalendar tradingDayCalendar;

    @Resource
    private HoldingNetWorthRefresher netWorthRefresher;
    /**
     * 取单个品种的总览行，供转换结果回显
     *
     * @param varietyKey 品种业务主键
     * @return 聚合行，无持有中持仓时只带出份额为 0 的空行
     */
    public HoldingVarietyVO rowOf(String varietyKey) {
        List<Holding> holdings = holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getVarietyKey, varietyKey)
                .eq(Holding::getStatus, HoldingStatus.HOLDING));
        HoldingVarietyVO row = new HoldingVarietyVO();
        row.setVarietyKey(varietyKey);
        row.setTotalShares(holdings.stream().map(Holding::getShares)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        if (holdings.isEmpty()) {
            row.setStatus(HoldingStatus.CLOSED);
            Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                    .eq(Variety::getVarietyKey, varietyKey));
            if (variety != null) {
                row.setVarietyName(variety.getVarietyName());
                row.setVarietyCode(variety.getVarietyCode());
            }
            return row;
        }
        return buildVarietyRow(varietyKey, holdings);
    }

    /**
     * 已清仓品种列表：持仓全部为 CLOSED 的品种，带出最后清仓日与历史买卖合计
     *
     * <p>清仓后品种会从总览里消失，历史买卖就再也改不了；这个列表把它们找回来。</p>
     *
     * @return 已清仓品种
     */
    public List<HoldingVarietyVO> closed() {
        // 先取所有持仓行的品种，再排除仍有持有中批次的
        List<Holding> holders = holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getStatus, HoldingStatus.HOLDING));
        Set<String> holdingKeys = holders.stream().map(Holding::getVarietyKey)
                .collect(Collectors.toSet());
        List<Holding> closedRows = holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getStatus, HoldingStatus.CLOSED));
        Map<String, List<Holding>> grouped = new LinkedHashMap<>();
        for (Holding row : closedRows) {
            if (holdingKeys.contains(row.getVarietyKey())) {
                continue;
            }
            grouped.computeIfAbsent(row.getVarietyKey(), key -> new ArrayList<>()).add(row);
        }
        List<HoldingVarietyVO> result = new ArrayList<>();
        for (Map.Entry<String, List<Holding>> entry : grouped.entrySet()) {
            result.add(closedRowOf(entry.getKey()));
        }
        // 最后清仓的排前面，最近处理过的先看到
        result.sort(Comparator.comparing(
                (HoldingVarietyVO row) -> row.getLastOpenDate() == null ? LocalDate.MIN
                        : row.getLastOpenDate()).reversed());
        return result;
    }

    /**
     * 拼一条已清仓品种的行：名称类型照品种表，份额与收益按变动历史合计
     *
     * @param varietyKey 品种业务主键
     * @return 已清仓行
     */
    private HoldingVarietyVO closedRowOf(String varietyKey) {
        HoldingVarietyVO row = new HoldingVarietyVO();
        row.setVarietyKey(varietyKey);
        row.setStatus(HoldingStatus.CLOSED);
        row.setTotalShares(BigDecimal.ZERO);
        Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, varietyKey));
        if (variety != null) {
            row.setVarietyName(variety.getVarietyName());
            row.setVarietyCode(variety.getVarietyCode());
            row.setVarietyType(variety.getVarietyType());
            row.setCategory(variety.getCategory());
            row.setCategoryLabel(variety.getCategory() == null ? null : variety.getCategory().getLabel());
            row.setConfirmed(variety.getConfirmed());
        }
        List<HoldingChange> changes = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, varietyKey)
                .orderBy(HoldingChange::getOpenDate, false));
        List<HoldingChange> trades = changeClassifier.resolve(changes).stream()
                .filter(HoldingChangeClassifier.ResolvedChange::isEffectiveTrade)
                .map(HoldingChangeClassifier.ResolvedChange::change)
                .toList();
        BigDecimal buyTotal = trades.stream()
                .filter(change -> change.getChangeType() == HoldingChangeType.BUY)
                .map(HoldingChange::getShares)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal sellTotal = trades.stream()
                .filter(change -> change.getChangeType() == HoldingChangeType.SELL)
                .map(HoldingChange::getShares)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        row.setBuySharesTotal(buyTotal);
        row.setSellSharesTotal(sellTotal);
        row.setLastOpenDate(trades.isEmpty() ? null : trades.get(0).getOpenDate());
        row.setNote("已清仓：累计买入 " + plain(buyTotal) + " 份、卖出 " + plain(sellTotal)
                + " 份，共 " + trades.size() + " 条变动记录");
        return row;
    }

    /**
     * 查询变动历史并带出品种名称与本次金额，按时间倒序
     *
     * @param request 查询请求
     * @return 变动历史列表
     */
    public List<HoldingChangeVO> listChanges(HoldingChangeQueryRequest request) {
        HoldingChangeQueryRequest query = request == null ? new HoldingChangeQueryRequest() : request;
        int limit = query.getLimit() == null || query.getLimit() <= 0 ? DEFAULT_CHANGE_LIMIT : query.getLimit();
        List<HoldingChange> all = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, query.getVarietyKey(), query.getVarietyKey() != null)
                .orderBy(HoldingChange::getId, false));
        List<HoldingChangeClassifier.ResolvedChange> selected = changeClassifier.resolve(all).stream()
                .filter(item -> query.getChangeType() == null
                        || query.getChangeType().equals(item.change().getChangeType()))
                .limit(limit)
                .toList();
        List<HoldingChangeVO> result = BeanUtil.copyToList(selected.stream()
                .map(HoldingChangeClassifier.ResolvedChange::change).toList(), HoldingChangeVO.class);
        for (int i = 0; i < selected.size(); i++) {
            HoldingChangeClassifier.ResolvedChange item = selected.get(i);
            HoldingChangeClassifier.Classification classification = item.classification();
            HoldingChangeVO vo = result.get(i);
            vo.setRecordType(classification.recordType());
            vo.setSourceType(classification.sourceType());
            vo.setRelatedChangeId(classification.relatedChangeId());
            vo.setNeedsReview(item.needsReview());
            vo.setEffective(item.effective());
        }
        fillVarietyNames(result);
        return result;
    }

    /**
     * 持仓总览，按品种聚合、带出名称与最新价并汇总市值与当日收益
     *
     * @return 总览视图
     */
    public HoldingOverviewVO overview() {
        List<Holding> holdings = holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getStatus, HoldingStatus.HOLDING)
                .orderBy(Holding::getVarietyKey, true));
        Map<String, List<Holding>> grouped = new LinkedHashMap<>();
        for (Holding holding : holdings) {
            grouped.computeIfAbsent(holding.getVarietyKey(), key -> new ArrayList<>()).add(holding);
        }

        List<HoldingVarietyVO> items = new ArrayList<>();
        BigDecimal totalValue = BigDecimal.ZERO;
        BigDecimal totalDayPnl = BigDecimal.ZERO;
        BigDecimal totalProfit = BigDecimal.ZERO;
        BigDecimal totalCostAmount = BigDecimal.ZERO;
        int missingPrice = 0;
        int missingDayPnl = 0;
        for (Map.Entry<String, List<Holding>> entry : grouped.entrySet()) {
            HoldingVarietyVO item = buildVarietyRow(entry.getKey(), entry.getValue());
            if (item.getMarketValue() == null) {
                missingPrice++;
            } else {
                totalValue = totalValue.add(item.getMarketValue());
            }
            if (item.getDailyProfitLoss() == null) {
                missingDayPnl++;
            } else {
                totalDayPnl = totalDayPnl.add(item.getDailyProfitLoss());
            }
            if (item.getTotalProfitLoss() != null) {
                totalProfit = totalProfit.add(item.getTotalProfitLoss());
            }
            if (item.getCostAmount() != null) {
                totalCostAmount = totalCostAmount.add(item.getCostAmount());
            }
            items.add(item);
        }
        items.sort(Comparator.comparing(HoldingVarietyVO::getVarietyKey));

        HoldingOverviewVO overview = new HoldingOverviewVO();
        overview.setVarietyCount(items.size());
        overview.setItems(items);
        overview.setTotalMarketValue(items.isEmpty() ? BigDecimal.ZERO
                : totalValue.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        overview.setTotalDailyProfitLoss(totalDayPnl.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        overview.setTotalProfitLoss(totalProfit.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        overview.setTotalCostAmount(totalCostAmount.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        overview.setTotalProfitRate(totalCostAmount.signum() == 0 ? BigDecimal.ZERO
                : totalProfit.multiply(BigDecimal.valueOf(100))
                        .divide(totalCostAmount, RATE_SCALE, RoundingMode.HALF_UP));
        List<String> notices = new ArrayList<>();
        if (missingPrice > 0) {
            notices.add(missingPrice + " 只品种暂无最新净值或行情，市值未计入合计");
        }
        if (missingDayPnl > 0) {
            notices.add(missingDayPnl + " 只品种缺当日涨跌幅，当日收益未计入合计");
        }
        if (!notices.isEmpty()) {
            overview.setNotice(String.join("；", notices));
        }
        return overview;
    }

    /**
     * 按品种汇总持有中份额与加权成本
     *
     * @param varietyKey 品种业务主键
     * @return 汇总视图
     */
    public HoldingSummaryVO summaryOf(String varietyKey) {
        HoldingSummaryVO summary = new HoldingSummaryVO();
        List<Holding> holdings = holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getVarietyKey, varietyKey)
                .eq(Holding::getStatus, HoldingStatus.HOLDING));
        if (holdings.isEmpty()) {
            summary.setHolding(Boolean.FALSE);
            return summary;
        }
        summary.setHolding(Boolean.TRUE);
        BigDecimal shares = holdings.stream().map(Holding::getShares).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal cost = holdings.stream()
                .map(holding -> holding.getShares().multiply(holding.getCostPrice()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        summary.setTotalShares(shares);
        summary.setAvgCostPrice(cost.divide(shares, PRICE_SCALE, RoundingMode.HALF_UP));
        return summary;
    }

    /**
     * 聚合单品种的总览行，带出名称、类型、最新价、当日收益与分红
     *
     * @param varietyKey 品种业务主键
     * @param holdings   该品种的持有中持仓
     * @return 聚合行
     */
    private HoldingVarietyVO buildVarietyRow(String varietyKey, List<Holding> holdings) {
        HoldingVarietyVO item = new HoldingVarietyVO();
        item.setVarietyKey(varietyKey);
        BigDecimal shares = holdings.stream().map(Holding::getShares).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal cost = holdings.stream()
                .map(holding -> holding.getShares().multiply(holding.getCostPrice()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        item.setTotalShares(shares);
        item.setAvgCostPrice(cost.divide(shares, PRICE_SCALE, RoundingMode.HALF_UP));
        item.setCostAmount(cost.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        item.setLastOpenDate(holdings.stream().map(Holding::getOpenDate)
                .max(LocalDate::compareTo).orElse(null));
        item.setStatus(HoldingStatus.HOLDING);
        item.setBatches(batchesOf(holdings));

        Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, varietyKey));
        if (variety != null) {
            item.setVarietyType(variety.getVarietyType());
            item.setVarietyCode(variety.getVarietyCode());
            item.setVarietyName(variety.getVarietyName());
            item.setCategory(variety.getCategory());
            item.setCategoryLabel(variety.getCategory() == null ? FundCategory.UNKNOWN.getLabel()
                    : variety.getCategory().getLabel());
            item.setConfirmed(variety.getConfirmed());
            item.setDividendMethod(variety.getDividendMethod() == null
                    ? DividendMethod.CASH : variety.getDividendMethod());
            item.setDividendOverrides(variety.getDividendOverrides());
        }
        LatestPrice price = latestPrice(variety);
        if (price != null) {
            item.setLatestPrice(price.value);
            item.setLatestPriceDate(price.date);
            item.setPriceSource(price.source);
            // 分红要先算出来，含分红的收益口径要用到它
            fillDividend(item, variety, holdings);
            BigDecimal marketValue = shares.multiply(price.value).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            BigDecimal profitLoss = marketValue.subtract(cost).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            item.setMarketValue(marketValue);
            item.setProfitLoss(profitLoss);
            item.setProfitRate(cost.signum() == 0 ? BigDecimal.ZERO
                    : profitLoss.multiply(BigDecimal.valueOf(100))
                            .divide(cost, RATE_SCALE, RoundingMode.HALF_UP));
            // 支付宝的「持有收益」含分红，单位净值除息后会掉，不加回分红会被读成亏损
            BigDecimal dividend = item.getDividendAmount() == null ? BigDecimal.ZERO : item.getDividendAmount();
            BigDecimal totalProfit = profitLoss.add(dividend).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
            item.setTotalProfitLoss(totalProfit);
            item.setTotalProfitRate(cost.signum() == 0 ? BigDecimal.ZERO
                    : totalProfit.multiply(BigDecimal.valueOf(100))
                            .divide(cost, RATE_SCALE, RoundingMode.HALF_UP));
            item.setDailyChangePercent(price.changePercent);
            item.setDailyProfitLoss(dailyProfitLoss(marketValue, price.changePercent));
        }
        return item;
    }

    /**
     * 把持有中持仓转成批次视图，供页面逐条更正或撤销
     *
     * @param holdings 持有中持仓
     * @return 批次列表，按建仓日期升序
     */
    private List<HoldingBatchVO> batchesOf(List<Holding> holdings) {
        List<HoldingBatchVO> batches = new ArrayList<>(holdings.size());
        for (Holding holding : holdings) {
            HoldingBatchVO batch = new HoldingBatchVO();
            batch.setId(holding.getId());
            batch.setShares(holding.getShares());
            batch.setCostPrice(holding.getCostPrice());
            batch.setCostAmount(holding.getShares().multiply(holding.getCostPrice())
                    .setScale(MONEY_SCALE, RoundingMode.HALF_UP));
            batch.setOpenDate(holding.getOpenDate());
            batch.setCreateTime(holding.getCreateTime());
            batches.add(batch);
        }
        batches.sort(Comparator.comparing(HoldingBatchVO::getOpenDate,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return batches;
    }

    /**
     * 按当日涨跌幅反推昨日市值，再与今日市值相减得到当日收益
     *
     * @param marketValue   今日市值
     * @param changePercent 当日涨跌幅，百分点
     * @return 当日收益金额，缺涨跌幅时为 null
     */
    private BigDecimal dailyProfitLoss(BigDecimal marketValue, BigDecimal changePercent) {
        if (marketValue == null || changePercent == null) {
            return null;
        }
        BigDecimal hundred = BigDecimal.valueOf(100);
        BigDecimal ratio = hundred.add(changePercent);
        if (ratio.signum() == 0) {
            return null;
        }
        BigDecimal previous = marketValue.multiply(hundred).divide(ratio, MONEY_SCALE, RoundingMode.HALF_UP);
        return marketValue.subtract(previous).setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 推算持仓期间现金分红，逐笔明细同时带出供核对
     *
     * @param item     聚合行，原地补分红字段
     * @param variety  品种
     * @param holdings 该品种的持有中持仓
     */
    private void fillDividend(HoldingVarietyVO item, Variety variety, List<Holding> holdings) {
        if (variety == null || variety.getVarietyCode() == null) {
            return;
        }
        BigDecimal shares = item.getTotalShares();
        if (shares == null || shares.signum() <= 0) {
            return;
        }
        // 每个批次各自从自己的建仓日起算，早批能拿到它应得的分红，再合并成一行
        BigDecimal perShareSum = BigDecimal.ZERO;
        // 每份分红是基金层面的全局值，同日多个批次必须去重，绝不能相加
        Map<LocalDate, BigDecimal> perShareByDate = new LinkedHashMap<>();
        // 同日实际拿到分红的份额，按批次累加，只有除息日已持有的批次才计入
        Map<LocalDate, BigDecimal> sharesByDate = new LinkedHashMap<>();
        for (Holding holding : holdings) {
            if (holding.getOpenDate() == null) {
                continue;
            }
            List<FundNetWorthPoint> history = fundNetWorthService.listRange(variety.getVarietyCode(),
                    holding.getOpenDate().minusDays(dividendCalculator.lookbackDays()), null);
            FundNetWorthPoint latest = latestPoint(history, item.getLatestPrice(), item.getLatestPriceDate());
            DividendCalculator.Result result = dividendCalculator.calculate(holding.getShares(),
                    holding.getOpenDate(), latest, history, item.getDividendMethod(),
                    dividendOverridesOf(variety));
            if (result == null) {
                return;
            }
            for (DividendCalculator.Distribution distribution : result.distributions()) {
                // 同一除息日只留一次每份金额，重复批次不再覆盖
                perShareByDate.putIfAbsent(distribution.date(), distribution.perShare());
                // 除息日当天买入的不享受该次分红，必须严格早于除息日才计入
                if (holding.getOpenDate().isBefore(distribution.date())) {
                    sharesByDate.merge(distribution.date(), holding.getShares(), BigDecimal::add);
                }
            }
        }
        // 总额由明细累加得出，避免「逐批四舍五入之和」与「按日汇总」差一分而对不上账
        BigDecimal total = BigDecimal.ZERO;
        List<HoldingDividendVO> details = new ArrayList<>();
        for (Map.Entry<LocalDate, BigDecimal> entry : perShareByDate.entrySet().stream()
                .sorted(Map.Entry.comparingByKey()).toList()) {
            HoldingDividendVO detail = new HoldingDividendVO();
            detail.setDate(entry.getKey());
            detail.setPerShare(entry.getValue().setScale(6, RoundingMode.HALF_UP));
            BigDecimal heldShares = sharesByDate.getOrDefault(entry.getKey(), BigDecimal.ZERO);
            detail.setAmount(entry.getValue().multiply(heldShares).setScale(MONEY_SCALE, RoundingMode.HALF_UP));
            detail.setShares(heldShares.setScale(2, RoundingMode.HALF_UP));
            details.add(detail);
            total = total.add(detail.getAmount());
            perShareSum = perShareSum.add(entry.getValue());
        }
        LocalDate since = holdings.stream().map(Holding::getOpenDate)
                .filter(Objects::nonNull).min(LocalDate::compareTo).orElse(null);
        item.setDividendAmount(total.setScale(MONEY_SCALE, RoundingMode.HALF_UP));
        item.setDividendDetails(details);
        item.setDividendNote(noteOfDividend(item.getDividendMethod(), since, details, perShareSum));
    }

    /**
     * 解析品种上逐次除息的分红方式覆盖，坏 JSON 按空表处理，不让一个脏字段卡住总览
     *
     * @param variety 品种
     * @return 除息日到分红方式的映射
     */
    private Map<LocalDate, DividendMethod> dividendOverridesOf(Variety variety) {
        Map<LocalDate, DividendMethod> result = new LinkedHashMap<>();
        if (variety == null || variety.getDividendOverrides() == null
                || variety.getDividendOverrides().isBlank()) {
            return result;
        }
        try {
            cn.hutool.json.JSONObject json = cn.hutool.json.JSONUtil.parseObj(variety.getDividendOverrides());
            for (String key : json.keySet()) {
                result.put(LocalDate.parse(key), DividendMethod.valueOf(json.getStr(key)));
            }
        } catch (RuntimeException e) {
            log.warn("分红覆盖表解析失败，按默认口径处理 varietyKey={}：{}", variety.getVarietyKey(), e.getMessage());
        }
        return result;
    }

    /**
     * 拼分红口径说明，红利再投与无除息两种情形必须各自说清
     *
     * @param method     分红方式
     * @param since      最早建仓日
     * @param details    逐笔明细
     * @param perShareSum 每份合计分红
     * @return 说明文字
     */
    private String noteOfDividend(DividendMethod method, LocalDate since, List<HoldingDividendVO> details,
                                  BigDecimal perShareSum) {
        if (method == DividendMethod.REINVEST) {
            return "分红方式为红利再投，分红已折成份额、不再单列现金；自 " + since + " 建仓以来共 "
                    + details.size() + " 次除息，每份合计 " + plain(perShareSum) + " 元";
        }
        if (details.isEmpty()) {
            return "自 " + since + " 建仓以来无除息记录";
        }
        return "自 " + since + " 建仓以来共 " + details.size() + " 次除息，每份合计 " + plain(perShareSum)
                + " 元，按当前份额折算，不含在浮盈亏内";
    }

    /**
     * 取最新净值点，库内有当期就用库内，否则用当次取到的最新价拼一个
     *
     * @param history   净值序列，可为空
     * @param price     最新价
     * @param priceDate 最新价日期
     * @return 最新净值点，取不到返回 null
     */
    private FundNetWorthPoint latestPoint(List<FundNetWorthPoint> history, BigDecimal price, LocalDate priceDate) {
        if (history == null || history.isEmpty()) {
            return price == null || priceDate == null ? null : new FundNetWorthPoint(priceDate, price, null, null);
        }
        FundNetWorthPoint last = history.get(history.size() - 1);
        if (price == null || priceDate == null || !priceDate.isAfter(last.getNetWorthDate())) {
            return last;
        }
        // 当日净值刚公布但库内还没落，用最新价补一个点，避免分红少算一天
        return new FundNetWorthPoint(priceDate, price, null, null);
    }

    /**
     * 取最新价，场内 ETF 用实时行情、其余用库内最新净值；库内从无净值时先按需拉一次上游
     *
     * @param variety 品种，可为 null
     * @return 最新价，取不到返回 null
     */
    private LatestPrice latestPrice(Variety variety) {
        if (variety == null || variety.getVarietyCode() == null) {
            return null;
        }
        if (variety.getVarietyType() == VarietyType.ETF) {
            try {
                MarketQuote quote = marketQuoteAdapter.quote(variety.getVarietyCode());
                if (quote != null && quote.getPrice() != null) {
                    String source = Boolean.TRUE.equals(quote.getRealtime()) ? "行情价（实时）" : "行情价（上一交易日）";
                    // 场内 ETF 没有单位净值口径，累计净值不参与分红推算
                    return new LatestPrice(quote.getPrice(), quote.getTradeDate(), source,
                            quote.getChangePercent(), null);
                }
            } catch (Exception e) {
                // 行情不可用不影响总览展示，回退净值
                log.warn("ETF 行情取数失败 code={}：{}", variety.getVarietyCode(), e.getMessage());
            }
        }
        List<FundNetWorthPoint> points = netWorthPoints(variety.getVarietyCode());
        for (int i = points.size() - 1; i >= 0; i--) {
            FundNetWorthPoint point = points.get(i);
            if (point.getUnitNetWorth() != null) {
                return new LatestPrice(point.getUnitNetWorth(), point.getNetWorthDate(),
                        "净值 " + point.getNetWorthDate(), point.getEquityReturn(),
                        point.getAccumulatedNetWorth());
            }
        }
        return null;
    }

    /**
     * 读库内近期净值；落后于应达日期时先按节流拉一次增量再读，避免长时间停机后市值停在旧日期
     *
     * @param fundCode 6 位基金代码
     * @return 净值序列，上游失败返回空列表
     */
    private List<FundNetWorthPoint> netWorthPoints(String fundCode) {
        LocalDate start = fundClock.today().minusDays(NET_WORTH_LOOKBACK_DAYS);
        List<FundNetWorthPoint> points = fundNetWorthService.listRange(fundCode, start, null);
        // 库内没有净值是首次拉取，落后于应达日期是停机漏更，两者都触发节流刷新
        if (points.isEmpty() || isBehindSchedule(fundCode)) {
        netWorthRefresher.refreshThrottled(fundCode);
            return fundNetWorthService.listRange(fundCode, start, null);
        }
        return points;
    }

    /**
     * 判断库内最新净值是否落后于应达日期，交易日 20 点后应达当日，其余时刻应达上一交易日
     *
     * @param fundCode 6 位基金代码
     * @return 落后返回 true
     */
    private boolean isBehindSchedule(String fundCode) {
        LocalDate latest = fundNetWorthService.latestDate(fundCode);
        if (latest == null) {
            return true;
        }
        return expectedNetWorthDate().isAfter(latest);
    }

    /**
     * 数值转可读文本
     *
     * @param value 数值
     * @return 文本
     */
    private String plain(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    /**
     * 最新价的内部载体
     */
    private record LatestPrice(BigDecimal value, LocalDate date, String source, BigDecimal changePercent,
                               BigDecimal accumulated) {
    }

    /**
     * 计算当前时刻净值应达的日期，非交易日与未过公布时刻时回退到更早的交易日
     *
     * @return 应达日期
     */
    private LocalDate expectedNetWorthDate() {
        LocalDateTime now = fundClock.now();
        LocalDate date = now.toLocalDate();
        // 净值一般晚于 20 点公布，之前只能期望上一交易日的数据
        if (!now.toLocalTime().isAfter(NET_WORTH_EXPECTED_TIME)) {
            date = date.minusDays(1);
        }
        // 周末与节假日没有净值，交给共享日历回退
        return tradingDayCalendar.onOrBefore(date);
    }

    /**
     * 为变动历史补品种名称与本次金额
     *
     * @param rows 变动历史视图
     */
    private void fillVarietyNames(List<HoldingChangeVO> rows) {
        if (rows.isEmpty()) {
            return;
        }
        for (HoldingChangeVO row : rows) {
            Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                    .eq(Variety::getVarietyKey, row.getVarietyKey()));
            if (variety != null) {
                row.setVarietyName(variety.getVarietyName());
            }
            if (row.getShares() != null && row.getUnitPrice() != null) {
                row.setAmount(row.getShares().multiply(row.getUnitPrice())
                        .setScale(MONEY_SCALE, RoundingMode.HALF_UP));
            }
        }
    }

}
