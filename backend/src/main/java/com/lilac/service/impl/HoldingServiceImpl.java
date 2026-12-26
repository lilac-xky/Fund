package com.lilac.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.lilac.adapter.model.MarketQuote;
import com.lilac.adapter.model.FundNetWorthPoint;
import com.lilac.adapter.quote.MarketQuoteAdapter;
import com.lilac.config.FundClock;
import com.lilac.engine.EstimateCacheInvalidator;
import com.lilac.engine.DividendCalculator;
import com.lilac.domain.dto.holding.HoldingBatchUpdateRequest;
import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingChangeQueryRequest;
import com.lilac.domain.dto.holding.HoldingChangeRevokeRequest;
import com.lilac.domain.dto.holding.HoldingChangeUpdateRequest;
import com.lilac.domain.dto.holding.HoldingConvertRequest;
import com.lilac.domain.dto.holding.HoldingQueryRequest;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.Holding;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.ledger.HoldingChangeClassifier;
import com.lilac.domain.ledger.HoldingLedgerReplayer;
import com.lilac.domain.vo.HoldingBatchVO;
import com.lilac.domain.vo.HoldingChangeVO;
import com.lilac.domain.vo.HoldingConvertVO;
import com.lilac.domain.vo.HoldingDividendVO;
import com.lilac.domain.vo.HoldingOverviewVO;
import com.lilac.domain.vo.HoldingSummaryVO;
import com.lilac.domain.vo.HoldingVO;
import com.lilac.domain.vo.HoldingVarietyVO;
import com.lilac.enums.DividendMethod;
import com.lilac.enums.FundCategory;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingRecordType;
import com.lilac.enums.HoldingSourceType;
import com.lilac.enums.HoldingStatus;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.enums.VarietyType;
import com.lilac.exception.BusinessException;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.HoldingMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundNetWorthService;
import com.lilac.service.FundSnapshotService;
import com.lilac.service.HoldingService;
import com.lilac.task.TradingDayCalendar;
import com.lilac.utils.ThrowUtils;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 持仓业务实现，买入校验、卖出先进先出、批次更正撤销与变动历史留痕
 */
@Slf4j
@Service
public class HoldingServiceImpl implements HoldingService {

    private static final int MAX_VARIETIES = 30;
    private static final int DEFAULT_CHANGE_LIMIT = 100;
    private static final int NET_WORTH_LOOKBACK_DAYS = 30;
    private static final int MONEY_SCALE = 2;
    private static final int PRICE_SCALE = 4;
    private static final int RATE_SCALE = 2;

    /**
     * holding_change.note 的列宽，超长会直接触发数据库截断异常
     */
    private static final int NOTE_MAX_LENGTH = 255;

    /**
     * 按需拉取净值的节流时长，分钟
     */
    private static final long SYNC_THROTTLE_MINUTES = 30;

    /**
     * 净值公布的期望时刻，过了该时刻交易日当日净值应已可用
     */
    private static final LocalTime NET_WORTH_EXPECTED_TIME = LocalTime.of(20, 0);

    /**
     * 按需拉取的节流表，基金代码到下次允许拉取的时间
     */
    private final Map<String, LocalDateTime> syncThrottle = new ConcurrentHashMap<>();

    /**
     * 反解卖出净值日时向前回看的自然日数，卖出成交净值日可能早于账单日一两天
     */
    private static final int NET_WORTH_SEARCH_BACK_DAYS = 10;

    /**
     * 反解卖出净值日时向后推进的自然日数，15 点后下单会顺延到下一交易日
     */
    private static final int NET_WORTH_SEARCH_AHEAD_DAYS = 5;

    /**
     * 按金额反算出的份额超出可卖份额时，允许按可卖份额计的最大比例
     */
    private static final BigDecimal SHORTFALL_TOLERANCE = new BigDecimal("0.03");

    @Resource
    private HoldingMapper holdingMapper;

    @Resource
    private HoldingChangeMapper holdingChangeMapper;

    @Resource
    private VarietyMapper varietyMapper;

    @Resource
    private FundNetWorthService fundNetWorthService;

    @Resource
    private FundSnapshotService fundSnapshotService;

    @Resource
    private MarketQuoteAdapter marketQuoteAdapter;

    @Resource
    private DividendCalculator dividendCalculator;

    @Resource
    private HoldingLedgerReplayer ledgerReplayer;

    @Resource
    private HoldingChangeClassifier changeClassifier;

    @Resource
    private FundClock fundClock;

    @Resource
    private TradingDayCalendar tradingDayCalendar;

    @Resource
    private EstimateCacheInvalidator estimateCacheInvalidator;

    /**
     * 统一查询未删除的持仓
     *
     * @param request 查询请求
     * @return 持仓视图列表
     */
    @Override
    public List<HoldingVO> listHolding(HoldingQueryRequest request) {
        HoldingQueryRequest query = request == null ? new HoldingQueryRequest() : request;
        List<Holding> rows = holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getVarietyKey, query.getVarietyKey(), query.getVarietyKey() != null)
                .eq(Holding::getStatus, query.getStatus(), query.getStatus() != null));
        return BeanUtil.copyToList(rows, HoldingVO.class);
    }

    /**
     * 买入入库并写入变动历史，校验失败抛 BusinessException
     *
     * @param request 买入请求
     * @return 新增的持仓
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public HoldingVO buy(HoldingBuyRequest request) {
        estimateCacheInvalidator.invalidateAfterCommit();
        // 红利再投补录要留下分红来源，普通买入不带备注
        String note = request == null || request.getNote() == null || request.getNote().isBlank()
                ? null : request.getNote().strip();
        return doBuy(request, note);
    }

    /**
     * 买入的实际实现，自带备注时用它替换默认的身份回显文案
     *
     * @param request 买入请求
     * @param note    变动留痕的备注，为空时写身份回显
     * @return 新增的持仓
     */
    private HoldingVO doBuy(HoldingBuyRequest request, String note) {
        ThrowUtils.throwIf(request == null, HttpsCodeEnum.PARAMS_ERROR);
        String varietyKey = trimKey(request.getVarietyKey());
        ThrowUtils.throwIf(varietyKey == null, HttpsCodeEnum.PARAMS_ERROR, "品种业务主键不能为空");
        // 金额与份额二选一：只有金额时按当日净值折算份额，这是支付宝订单补录的主路径
        // 手填了非法份额沿用旧契约文案，先于「二选一」拦下，避免报错文案漂移
        ThrowUtils.throwIf(request.getShares() != null && request.getShares().signum() <= 0,
                HttpsCodeEnum.PARAMS_ERROR, "份额必须为正数");
        ThrowUtils.throwIf(
                (request.getShares() == null || request.getShares().signum() <= 0)
                        && (request.getAmount() == null || request.getAmount().signum() <= 0),
                HttpsCodeEnum.PARAMS_ERROR, "买入份额或买入金额必须填一个，且为正数");
        ThrowUtils.throwIf(request.getAmount() != null && request.getAmount().signum() < 0,
                HttpsCodeEnum.PARAMS_ERROR, "买入金额不能为负数");
        // 手填了成本价就沿用旧契约：非法值在这里拦下，不落到净值折算的报错上
        ThrowUtils.throwIf(request.getCostPrice() != null && request.getCostPrice().signum() <= 0,
                HttpsCodeEnum.PARAMS_ERROR, "成本价必须为正数，为 0 无法计算盈亏");

        Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, varietyKey));
        ThrowUtils.throwIf(variety == null, HttpsCodeEnum.PARAMS_ERROR,
                "品种 " + varietyKey + " 尚未注册，请先通过代码消歧确认身份");
        ThrowUtils.throwIf(!Boolean.TRUE.equals(variety.getConfirmed()), HttpsCodeEnum.PARAMS_ERROR,
                "品种 " + varietyKey + " 类型待确认，请先指定类型再录入持仓");

        // 上限按「有持有中持仓的品种数」计算，已清仓的品种不占额度
        List<Holding> allHolding = holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getStatus, HoldingStatus.HOLDING));
        long holdingVarieties = allHolding.stream().map(Holding::getVarietyKey).distinct().count();
        boolean alreadyHeld = allHolding.stream().anyMatch(holding -> varietyKey.equals(holding.getVarietyKey()));
        if (!alreadyHeld && holdingVarieties >= MAX_VARIETIES) {
            throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR,
                    "持仓已达 " + MAX_VARIETIES + " 只上限，请先清仓或分批处理");
        }

        LocalDate openDate = request.getOpenDate() == null ? fundClock.today() : request.getOpenDate();
        // 份额与成本价按「金额 → 当日净值」解析；手填份额的走原路径，成本价缺省也带当日净值
        BuyFigure figure = resolveBuyFigure(variety, request, openDate);
        ThrowUtils.throwIf(figure == null, HttpsCodeEnum.PARAMS_ERROR,
                noNetWorthReason(variety, openDate));
        // 募集期买入的确认日会早于成立日，净值落在成立日，批次日期要跟着落到那天
        openDate = figure.openDate() == null ? openDate : figure.openDate();
        boolean backdated = ledgerReplayer.hasSellOnOrAfter(varietyKey, openDate);

        Holding holding = new Holding();
        holding.setVarietyKey(varietyKey);
        holding.setShares(figure.shares());
        holding.setCostPrice(figure.costPrice());
        holding.setOpenDate(openDate);
        holding.setStatus(HoldingStatus.HOLDING);
        holdingMapper.insertSelective(holding);

        BigDecimal after = totalShares(varietyKey);
        // 备注只在真有说明时写；「身份回显」这类可由品种行推出的信息不再塞进留痕
        saveChange(varietyKey, HoldingChangeType.BUY, figure.shares(), figure.costPrice(), after,
                holding.getOpenDate(), note, holding.getId(), null, request.getTradeNo(),
                HoldingRecordType.TRADE, sourceTypeOf(request.getTradeNo()), null);
        // 补录的买入早于已有卖出时，那些卖出该扣哪一批会变，整只基金重放一遍
        if (backdated && ledgerReplayer.reconciles(varietyKey)) {
            ledgerReplayer.rebuildOrFail(varietyKey);
        }
        log.info("买入入库 varietyKey={} shares={} cost={} 金额={}", varietyKey,
                figure.shares(), figure.costPrice(), request.getAmount());
        return BeanUtil.copyProperties(holding, HoldingVO.class);
    }

    /**
     * 解析买入的份额与成本价：手填份额以手填为准，只有金额时按当日或之前最近净值折算
     *
     * @param variety  品种
     * @param request  买入请求
     * @param openDate 建仓日期
     * @return 份额、成本价与实际计价日，净值取不到且无法拉取时为 null
     */
    private BuyFigure resolveBuyFigure(Variety variety, HoldingBuyRequest request, LocalDate openDate) {
        if (request.getShares() != null && request.getShares().signum() > 0
                && request.getCostPrice() != null && request.getCostPrice().signum() > 0) {
            return new BuyFigure(request.getShares(), request.getCostPrice(), null);
        }
        if (request.getAmount() == null || request.getAmount().signum() <= 0) {
            // 只缺成本价：用当日净值补上，份额已有
            if (request.getShares() != null && request.getShares().signum() > 0) {
                FundNetWorthPoint point = netWorthForBuy(variety, openDate);
                if (point == null || point.getUnitNetWorth() == null) {
                    return null;
                }
                return new BuyFigure(request.getShares(), point.getUnitNetWorth(),
                        pricedDate(point, openDate));
            }
            return null;
        }
        FundNetWorthPoint point = netWorthForBuy(variety, openDate);
        if (point == null || point.getUnitNetWorth() == null) {
            return null;
        }
        // 手填份额 + 金额：成本价由金额反推；只有金额：份额与成本价都由净值折算
        if (request.getShares() != null && request.getShares().signum() > 0) {
            return new BuyFigure(request.getShares(), request.getAmount()
                    .divide(request.getShares(), PRICE_SCALE, RoundingMode.HALF_UP),
                    pricedDate(point, openDate));
        }
        BigDecimal shares = request.getAmount().divide(point.getUnitNetWorth(), 2, RoundingMode.HALF_UP);
        return new BuyFigure(shares, point.getUnitNetWorth(), pricedDate(point, openDate));
    }

    /**
     * 取买入计价用的净值点：建仓日早于净值首日时说明基金还在募集期，按成立日净值（面值 1.0000）折算
     *
     * @param variety  品种
     * @param openDate 建仓日期
     * @return 净值点，取不到返回 null
     */
    private FundNetWorthPoint netWorthForBuy(Variety variety, LocalDate openDate) {
        FundNetWorthPoint point = netWorthOnOrBefore(variety, openDate);
        if (point != null) {
            return point;
        }
        if (variety == null || variety.getVarietyCode() == null) {
            return null;
        }
        // 库内首条净值就是成立日净值，募集期认购按它折算
        List<FundNetWorthPoint> head = fundNetWorthService.listRange(variety.getVarietyCode(), null, openDate.plusDays(30));
        if (head.isEmpty()) {
            return null;
        }
        FundNetWorthPoint first = head.get(0);
        return first.getNetWorthDate() != null && first.getNetWorthDate().isAfter(openDate) ? first : null;
    }

    /**
     * 取实际计价日：净值日晚于确认日说明基金当时还没成立，批次日期要落到净值日
     *
     * @param point    计价用的净值点
     * @param openDate 请求的确认日
     * @return 计价日，与确认日一致时返回 null 表示无需改动
     */
    private LocalDate pricedDate(FundNetWorthPoint point, LocalDate openDate) {
        if (point.getNetWorthDate() == null || !point.getNetWorthDate().isAfter(openDate)) {
            return null;
        }
        log.info("确认日 {} 早于该基金净值首日 {}，按净值的计价日建仓", openDate, point.getNetWorthDate());
        return point.getNetWorthDate();
    }

    /**
     * 拼「取不到净值」的可读原因，区分基金当时尚未成立与纯粹缺数据
     *
     * @param variety  品种
     * @param openDate 建仓日期
     * @return 原因
     */
    private String noNetWorthReason(Variety variety, LocalDate openDate) {
        LocalDate earliest = variety == null || variety.getVarietyCode() == null
                ? null : fundNetWorthService.earliestDate(variety.getVarietyCode());
        // 净值首日晚于建仓日，说明这一天基金还不存在，让使用者改日期而不是去等净值
        if (earliest != null && earliest.isAfter(openDate)) {
            return "该基金净值自 " + earliest + " 起才有（多为新基金成立日），" + openDate
                    + " 尚未成立，无法按金额折算；请确认这笔的确认日，或手填份额与成本价";
        }
        return "库内没有 " + openDate + " 当日或之前的净值，无法按金额折算；"
                + "请打开一次持仓总览拉取净值，或直接手填份额与成本价";
    }

    /**
     * 取建仓日当日或之前最近的一个净值点；库内没有更晚数据时先拉一次上游
     *
     * @param variety  品种
     * @param openDate 建仓日期
     * @return 净值点，取不到返回 null
     */
    private FundNetWorthPoint netWorthOnOrBefore(Variety variety, LocalDate openDate) {
        String code = variety.getVarietyCode();
        List<FundNetWorthPoint> points = fundNetWorthService.listRange(code, openDate.minusDays(30), openDate);
        if (!points.isEmpty()) {
            return points.get(points.size() - 1);
        }
        LocalDate latest = fundNetWorthService.latestDate(code);
        // 库内数据晚于建仓日也会落空（补录很早的日期），这种情况不值得打上游
        if (latest != null && !latest.isBefore(openDate)) {
            return null;
        }
        refreshThrottled(code);
        points = fundNetWorthService.listRange(code, openDate.minusDays(30), openDate);
        return points.isEmpty() ? null : points.get(points.size() - 1);
    }

    /**
     * 买入解析结果，计价日为 null 表示沿用请求里的建仓日
     */
    private record BuyFigure(BigDecimal shares, BigDecimal costPrice, LocalDate openDate) {
    }

    /**
     * 卖出按先进先出扣减持仓，扣完置为已清仓并逐笔留痕
     *
     * @param request 卖出请求
     * @return 变动后该品种的剩余持仓
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<HoldingVO> sell(HoldingSellRequest request) {
        estimateCacheInvalidator.invalidateAfterCommit();
        ThrowUtils.throwIf(request == null, HttpsCodeEnum.PARAMS_ERROR);
        String varietyKey = trimKey(request.getVarietyKey());
        ThrowUtils.throwIf(varietyKey == null, HttpsCodeEnum.PARAMS_ERROR, "品种业务主键不能为空");
        // 支付宝订单只有金额，缺份额时按卖出日与附近的净值反解出份额与成交净值
        BigDecimal sellShares = resolveSellShares(request, varietyKey);
        ThrowUtils.throwIf(sellShares == null || sellShares.signum() <= 0,
                HttpsCodeEnum.PARAMS_ERROR, "卖出份额必须为正数");
        // 补录时可以指定过去的成交日，缺省仍是当天
        LocalDate tradeDate = request.getTradeDate() == null ? fundClock.today() : request.getTradeDate();
        ThrowUtils.throwIf(tradeDate.isAfter(fundClock.today()), HttpsCodeEnum.PARAMS_ERROR,
                "卖出日期不能晚于今天");

        BigDecimal available = totalShares(varietyKey);
        ThrowUtils.throwIf(available.signum() <= 0, HttpsCodeEnum.PARAMS_ERROR,
                "品种 " + varietyKey + " 没有持有中的持仓，无法卖出");
        // 清仓语义：账单标注清仓、或卖出量与持有量差不到 1% 时，把剩余份额一并卖掉
        boolean clearAll = Boolean.TRUE.equals(request.getClearAll())
                || withinRoundingGap(sellShares, available);
        if (clearAll) {
            sellShares = available;
        } else if (Boolean.TRUE.equals(request.getTolerateShortfall())) {
            // 账单反算的份额允许小幅超出，超出部分按可卖份额计；超出太多说明是真缺记录，仍要报错
            sellShares = capToSellable(sellShares, varietyKey, tradeDate);
        }
        ThrowUtils.throwIf(!clearAll && sellShares.compareTo(available) > 0,
                HttpsCodeEnum.PARAMS_ERROR,
                "卖出份额超过当前持有 " + plain(available) + " 份");
        ThrowUtils.throwIf(sellShares.signum() <= 0, HttpsCodeEnum.PARAMS_ERROR,
                tradeDate + " 当日尚无已建仓的批次，无法按该日期卖出");

        // 账本本就对得上时先记这笔卖出去回放整只基金，补录早前的卖出不会再被后续卖出抢走批次
        if (ledgerReplayer.reconciles(varietyKey)) {
            return sellByLedger(request, varietyKey, tradeDate, sellShares);
        }
        // 账本与页面已经对不上（老数据只追加过更正说明），退回就地先进先出，避免静默改错账
        log.warn("持仓账本回放与页面不一致，卖出退回先进先出 varietyKey={}", varietyKey);
        return sellByFifo(request, varietyKey, tradeDate, sellShares, available, clearAll);
    }

    /**
     * 按整只基金回放的方式记账：先写卖出留痕，再按日期重放，跑不通就整体回滚
     *
     * @param request    卖出请求
     * @param varietyKey 品种业务主键
     * @param tradeDate  卖出日
     * @param sellShares 卖出份额
     * @return 变动后仍持有中的持仓
     */
    private List<HoldingVO> sellByLedger(HoldingSellRequest request, String varietyKey,
                                         LocalDate tradeDate, BigDecimal sellShares) {
        HoldingChange change = insertSellChange(request, varietyKey, tradeDate, sellShares);
        List<HoldingLedgerReplayer.Event> events = ledgerReplayer.events(varietyKey);
        HoldingLedgerReplayer.Outcome outcome = ledgerReplayer.replay(events);
        // 份额不足说明这条流水在日期上排不进去，删掉刚写的留痕并明确告诉使用者缺什么
        if (outcome.conflict() != null) {
            holdingChangeMapper.deleteById(change.getId());
            throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR,
                    "按卖出日 " + tradeDate + " 口径只有 "
                            + plain(stillHeldAfterConflict(varietyKey, tradeDate, sellShares))
                            + " 份已建仓，请核对卖出日期或份额（账本明细：" + outcome.conflict() + "）");
        }
        ledgerReplayer.rebuild(varietyKey, outcome);
        // 回放才知道这笔扣了哪几批，把明细补进备注，历史里仍然看得出先进先出的路径
        change.setNote(clipNote(mergeNote(sellNote(request), deductDetail(varietyKey, sellShares, tradeDate))));
        holdingChangeMapper.update(change);
        log.info("卖出记账 varietyKey={} shares={} 卖出日={} 留痕={}", varietyKey, sellShares,
                tradeDate, change.getId());
        return listHolding(byVariety(varietyKey)).stream()
                .filter(holding -> holding.getStatus() == HoldingStatus.HOLDING)
                .toList();
    }

    /**
     * 算出按某卖出日口径实际可卖的份额，用于报错时说清到底卡在多少份
     *
     * @param varietyKey 品种业务主键
     * @param tradeDate  卖出日
     * @param requested  申请卖出的份额
     * @return 可卖份额，可卖不足申请时返回可卖值
     */
    private BigDecimal stillHeldAfterConflict(String varietyKey, LocalDate tradeDate, BigDecimal requested) {
        BigDecimal sellable = holdingMapper.selectListByQuery(QueryWrapper.create()
                        .eq(Holding::getVarietyKey, varietyKey)
                        .eq(Holding::getStatus, HoldingStatus.HOLDING)).stream()
                .filter(holding -> holding.getOpenDate() == null || !holding.getOpenDate().isAfter(tradeDate))
                .map(Holding::getShares)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return sellable.min(requested);
    }

    /**
     * 就地先进先出记账，用于账本此前已经对不上的兜底路径
     *
     * @param request    卖出请求
     * @param varietyKey 品种业务主键
     * @param tradeDate  卖出日
     * @param sellShares 卖出份额
     * @param available  当前持有合计
     * @param clearAll   是否按清仓处理
     * @return 变动后仍持有中的持仓
     */
    private List<HoldingVO> sellByFifo(HoldingSellRequest request, String varietyKey,
                                       LocalDate tradeDate, BigDecimal sellShares,
                                       BigDecimal available, boolean clearAll) {
        List<Holding> holdings = holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getVarietyKey, varietyKey)
                .eq(Holding::getStatus, HoldingStatus.HOLDING)
                .orderBy(Holding::getOpenDate, true)
                .orderBy(Holding::getId, true));
        // 先进先出：按建仓日期从早到晚逐条扣减，补录早前的卖出只扣当时已存在的批次
        List<Holding> deductables = holdings.stream()
                .filter(holding -> holding.getOpenDate() == null || !holding.getOpenDate().isAfter(tradeDate))
                .toList();
        BigDecimal deductable = deductables.stream()
                .map(Holding::getShares)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        ThrowUtils.throwIf(deductable.signum() <= 0, HttpsCodeEnum.PARAMS_ERROR,
                tradeDate + " 当日尚无已建仓的批次，无法按该日期卖出");
        ThrowUtils.throwIf(!clearAll && sellShares.compareTo(deductable) > 0,
                HttpsCodeEnum.PARAMS_ERROR,
                "按卖出日 " + tradeDate + " 口径只有 " + plain(deductable) + " 份已建仓，"
                        + "请核对卖出日期或份额");

        BigDecimal remaining = sellShares;
        List<String> deductNotes = new ArrayList<>();
        BigDecimal weightedCost = BigDecimal.ZERO;
        for (Holding holding : deductables) {
            if (remaining.signum() <= 0) {
                break;
            }
            BigDecimal take = holding.getShares().min(remaining);
            weightedCost = weightedCost.add(take.multiply(holding.getCostPrice()));
            deductNotes.add(plain(take) + " 份（" + plain(holding.getCostPrice()) + " 元/份，买入 "
                    + holding.getOpenDate() + "）");
            BigDecimal left = holding.getShares().subtract(take);
            remaining = remaining.subtract(take);
            holding.setShares(left);
            if (left.signum() == 0) {
                holding.setStatus(HoldingStatus.CLOSED);
            }
            holdingMapper.update(holding);
        }

        BigDecimal avgPrice = request.getUnitPrice() != null && request.getUnitPrice().signum() > 0
                ? request.getUnitPrice()
                : weightedCost.divide(sellShares, PRICE_SCALE, RoundingMode.HALF_UP);
        BigDecimal after = totalShares(varietyKey);
        String priceNote = request.getUnitPrice() != null && request.getUnitPrice().signum() > 0
                ? "按订单净值 " + plain(request.getUnitPrice()) + " 元/份记账，扣减 "
                        + String.join("、", deductNotes)
                : "按先进先出扣减 " + String.join("、", deductNotes);
        // 账单导入的转换转出侧走的是卖出接口，备注要写明来由，否则历史里看着像普通卖出
        if (request.getNote() != null && !request.getNote().isBlank()) {
            priceNote = request.getNote().strip() + "；" + priceNote;
        }
        saveChange(varietyKey, HoldingChangeType.SELL, sellShares, avgPrice, after,
                tradeDate, priceNote, null, available, request.getTradeNo(),
                HoldingRecordType.TRADE, sourceTypeOf(request.getTradeNo()), null);
        log.info("卖出扣减 varietyKey={} shares={} 均价={} 卖出日={}", varietyKey, sellShares,
                avgPrice, tradeDate);
        return listHolding(byVariety(varietyKey)).stream()
                .filter(holding -> holding.getStatus() == HoldingStatus.HOLDING)
                .toList();
    }

    /**
     * 写入一条卖出留痕，份额与净值先落库，份额前后的合计由回放补齐
     *
     * @param request    卖出请求
     * @param varietyKey 品种业务主键
     * @param tradeDate  卖出日
     * @param sellShares 卖出份额
     * @return 已写入的留痕
     */
    private HoldingChange insertSellChange(HoldingSellRequest request, String varietyKey,
                                           LocalDate tradeDate, BigDecimal sellShares) {
        HoldingChange change = new HoldingChange();
        change.setTradeNo(request.getTradeNo() == null || request.getTradeNo().isBlank()
                ? null : request.getTradeNo().strip());
        change.setVarietyKey(varietyKey);
        change.setChangeType(HoldingChangeType.SELL);
        change.setShares(sellShares);
        change.setUnitPrice(request.getUnitPrice() != null && request.getUnitPrice().signum() > 0
                ? request.getUnitPrice() : null);
        change.setOpenDate(tradeDate);
        change.setNote(clipNote(sellNote(request)));
        change.setRecordType(HoldingRecordType.TRADE);
        change.setSourceType(sourceTypeOf(change.getTradeNo()));
        holdingChangeMapper.insertSelective(change);
        return change;
    }

    /**
     * 拼卖出留痕的备注，账单导入要写明来由，免得历史里看着像普通卖出
     *
     * @param request 卖出请求
     * @return 备注
     */
    private String sellNote(HoldingSellRequest request) {
        String note = request.getNote();
        return note == null || note.isBlank() ? "按先进先出扣减" : note.strip() + "；按先进先出扣减";
    }

    /**
     * 把补充说明接在已有备注后面，已有备注以它结尾时不重复追加
     *
     * @param note   原备注
     * @param extra  追加说明，为空返回原备注
     * @return 合并后的备注
     */
    private String mergeNote(String note, String extra) {
        if (extra == null || extra.isBlank()) {
            return note;
        }
        return note == null || note.isBlank() ? extra : note + "；" + extra;
    }

    /**
     * 按卖出日回放一遍，列出这笔卖出实际扣了哪几批，供留痕展示
     *
     * @param varietyKey 品种业务主键
     * @param sellShares 卖出份额
     * @param tradeDate  卖出日
     * @return 扣减明细，拼不出来返回空串
     */
    private String deductDetail(String varietyKey, BigDecimal sellShares, LocalDate tradeDate) {
        return ledgerReplayer.deductDetail(varietyKey, sellShares, tradeDate);
    }

    /**
     * 只允许卖到该日期为止已建仓的份额，用于按金额反算出的份额小幅超出时的兜底
     *
     * @param sellShares 反算出的份额
     * @param varietyKey 品种业务主键
     * @param tradeDate  卖出日
     * @return 可卖份额
     */
    private BigDecimal capToSellable(BigDecimal sellShares, String varietyKey, LocalDate tradeDate) {
        BigDecimal sellable = holdingMapper.selectListByQuery(QueryWrapper.create()
                        .eq(Holding::getVarietyKey, varietyKey)
                        .eq(Holding::getStatus, HoldingStatus.HOLDING)).stream()
                .filter(holding -> holding.getOpenDate() == null || !holding.getOpenDate().isAfter(tradeDate))
                .map(Holding::getShares)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sellShares.compareTo(sellable) <= 0 || sellable.signum() <= 0) {
            return sellShares;
        }
        // 净值日差一天会让反算份额偏大一两个百分点，这类只按已建仓份额处理
        BigDecimal gap = sellShares.subtract(sellable);
        if (gap.divide(sellable, 6, RoundingMode.HALF_UP).compareTo(SHORTFALL_TOLERANCE) > 0) {
            return sellShares;
        }
        log.info("按金额反算的份额小幅超出，按已建仓份额处理 varietyKey={} 反算={} 可卖={}",
                varietyKey, plain(sellShares), plain(sellable));
        return sellable;
    }

    /**
     * 解析卖出份额：手填份额优先，只有金额时在成交日附近反解出「回乘金额对得上」的净值日
     *
     * @param request    卖出请求
     * @param varietyKey 品种业务主键
     * @return 份额，无法确定返回 null
     */
    private BigDecimal resolveSellShares(HoldingSellRequest request, String varietyKey) {
        if (request.getShares() != null && request.getShares().signum() > 0) {
            return request.getShares();
        }
        if (request.getAmount() == null || request.getAmount().signum() <= 0) {
            return null;
        }
        Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, varietyKey));
        if (variety == null) {
            return null;
        }
        LocalDate tradeDate = request.getTradeDate() == null ? fundClock.today() : request.getTradeDate();
        List<FundNetWorthPoint> window = fundNetWorthService.listRange(variety.getVarietyCode(),
                tradeDate.minusDays(NET_WORTH_SEARCH_BACK_DAYS), tradeDate.plusDays(NET_WORTH_SEARCH_AHEAD_DAYS));
        if (window.isEmpty()) {
            FundNetWorthPoint point = netWorthOnOrBefore(variety, tradeDate);
            if (point == null || point.getUnitNetWorth() == null || point.getUnitNetWorth().signum() <= 0) {
                return null;
            }
            request.setUnitPrice(point.getUnitNetWorth());
            return request.getAmount().divide(point.getUnitNetWorth(), 2, RoundingMode.HALF_UP);
        }
        // 这里不能用当前持有量过滤候选：份额正是要反解的未知数，反过来限制会让候选全落空
        NavMatch match = matchNav(request.getAmount(), window, tradeDate);
        if (match == null) {
            // 反解不唯一时退回「成交日当日或之前最近净值」，与买入的折算口径一致
            FundNetWorthPoint point = netWorthOnOrBefore(variety, tradeDate);
            if (point == null || point.getUnitNetWorth() == null || point.getUnitNetWorth().signum() <= 0) {
                return null;
            }
            request.setUnitPrice(point.getUnitNetWorth());
            return request.getAmount().divide(point.getUnitNetWorth(), 2, RoundingMode.HALF_UP);
        }
        request.setUnitPrice(match.netWorth());
        log.info("卖出净值日反解 varietyKey={} 账单日={} 成交净值日={} 净值={}", varietyKey, tradeDate,
                match.date(), plain(match.netWorth()));
        return match.shares();
    }

    /**
     * 在净值窗口里找能回乘出账单金额的净值日，同分时取离成交日最近的
     *
     * @param amount    账单金额
     * @param window    窗口内净值，按日期升序
     * @param tradeDate 账单成交日
     * @return 匹配结果，都对不上返回 null
     */
    private NavMatch matchNav(BigDecimal amount, List<FundNetWorthPoint> window, LocalDate tradeDate) {
        NavMatch best = null;
        for (FundNetWorthPoint point : window) {
            BigDecimal nav = point.getUnitNetWorth();
            if (nav == null || nav.signum() <= 0) {
                continue;
            }
            BigDecimal shares = amount.divide(nav, 2, RoundingMode.HALF_UP);
            if (shares.signum() <= 0) {
                continue;
            }
            // 回乘必须回到账单金额到分，否则这个净值日只是「挨得近」而不是「成交的」
            if (shares.multiply(nav).setScale(MONEY_SCALE, RoundingMode.HALF_UP)
                    .subtract(amount).abs().compareTo(new BigDecimal("0.01")) > 0) {
                continue;
            }
            NavMatch candidate = new NavMatch(point.getNetWorthDate(), nav, shares);
            if (best == null || closer(candidate.date(), best.date(), tradeDate)) {
                best = candidate;
            }
        }
        return best;
    }

    /**
     * 判断候选净值日是否比当前最优更贴近成交日
     *
     * @param candidate 候选日期
     * @param current   当前最优日期
     * @param tradeDate 成交日
     * @return 更近返回 true
     */
    private boolean closer(LocalDate candidate, LocalDate current, LocalDate tradeDate) {
        if (candidate == null) {
            return false;
        }
        if (current == null) {
            return true;
        }
        return Math.abs(candidate.toEpochDay() - tradeDate.toEpochDay())
                < Math.abs(current.toEpochDay() - tradeDate.toEpochDay());
    }

    /**
     * 卖出净值反解结果，净值日、净值与份额一起给出
     */
    private record NavMatch(LocalDate date, BigDecimal netWorth, BigDecimal shares) {
    }

    /**
     * 更正某个持仓批次的份额、成本价与建仓日期，供录入出错时改成正确值
     *
     * @param request 更正请求
     * @return 更正后的持仓
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public HoldingVO updateBatch(HoldingBatchUpdateRequest request) {
        estimateCacheInvalidator.invalidateAfterCommit();
        ThrowUtils.throwIf(request == null || request.getId() == null, HttpsCodeEnum.PARAMS_ERROR,
                "持仓批次主键不能为空");
        Holding holding = holdingMapper.selectOneById(request.getId());
        ThrowUtils.throwIf(holding == null, HttpsCodeEnum.NOT_FOUND_ERROR,
                "持仓批次 " + request.getId() + " 不存在或已撤销");
        ThrowUtils.throwIf(request.getShares() == null || request.getShares().signum() <= 0,
                HttpsCodeEnum.PARAMS_ERROR, "份额必须为正数");
        ThrowUtils.throwIf(request.getCostPrice() == null || request.getCostPrice().signum() <= 0,
                HttpsCodeEnum.PARAMS_ERROR, "成本价必须为正数，为 0 无法计算盈亏");
        BigDecimal sold = soldShares(holding);
        ThrowUtils.throwIf(request.getShares().compareTo(sold) < 0, HttpsCodeEnum.PARAMS_ERROR,
                "该批次已卖出 " + plain(sold) + " 份，份额不能改到比已卖出的还少");

        BigDecimal oldShares = holding.getShares();
        BigDecimal oldCost = holding.getCostPrice();
        LocalDate oldOpenDate = holding.getOpenDate();
        // 必须在改动留痕之前判断：改完这笔后两侧必然不一致，那时再比就没有意义
        boolean ledgerTrusted = ledgerReplayer.reconciles(holding.getVarietyKey());
        String auditNote = "更正批次 " + holding.getId() + "：" + plain(oldShares) + " 份 @ " + plain(oldCost)
                + " 元/份（建仓 " + oldOpenDate + "）→ " + plain(request.getShares()) + " 份 @ "
                + plain(request.getCostPrice()) + " 元/份（建仓 " + (request.getOpenDate() == null
                ? oldOpenDate : request.getOpenDate()) + "）";
        // 回放以买入留痕为准，批次改了必须把对应留痕一起改，否则重放会退回旧值
        HoldingChange origin = buyChangeOf(holding.getId());
        if (origin != null) {
            origin.setShares(request.getShares());
            origin.setUnitPrice(request.getCostPrice());
            if (request.getOpenDate() != null) {
                origin.setOpenDate(request.getOpenDate());
            }
            holdingChangeMapper.update(origin);
            // 变动历史是审计记录，不就地改旧行，只追加一条更正说明把前后值写清楚
            saveChange(holding.getVarietyKey(), HoldingChangeType.BUY, request.getShares(),
                    request.getCostPrice(), totalShares(holding.getVarietyKey()),
                    request.getOpenDate() == null ? oldOpenDate : request.getOpenDate(),
                    auditNote, holding.getId(), null, null,
                    HoldingRecordType.CORRECTION, HoldingSourceType.SYSTEM, origin.getId());
        } else {
            // 早期批次没有买入留痕，回放看不见它；补一条真正的买入事件，而不是只写审计说明
            saveChange(holding.getVarietyKey(), HoldingChangeType.BUY, request.getShares(),
                    request.getCostPrice(), totalShares(holding.getVarietyKey()),
                    request.getOpenDate() == null ? oldOpenDate : request.getOpenDate(),
                    "补录原始批次 " + holding.getId() + "：" + auditNote, holding.getId(), null, null,
                    HoldingRecordType.TRADE, HoldingSourceType.SYSTEM, null);
            // 补完留痕后账本才完整，这一笔必须重放，否则批次与留痕脱节
            ledgerTrusted = true;
        }
        if (ledgerTrusted) {
            ledgerReplayer.rebuildOrFail(holding.getVarietyKey());
        } else {
            // 老基金账本与页面本就不一致，回放会把历次更正算回去，这里只改这一批
            holding.setShares(request.getShares());
            holding.setCostPrice(request.getCostPrice());
            if (request.getOpenDate() != null) {
                holding.setOpenDate(request.getOpenDate());
            }
            holdingMapper.update(holding);
        }
        log.info("持仓批次已更正 id={} key={} shares={} cost={} 回放={}", holding.getId(),
                holding.getVarietyKey(), request.getShares(), request.getCostPrice(), ledgerTrusted);
        return BeanUtil.copyProperties(holdingMapper.selectOneById(request.getId()), HoldingVO.class);
    }

    /**
     * 取某持仓批次对应的原始买入留痕
     *
     * @param holdingId 持仓批次主键
     * @return 留痕，老数据没有留痕时返回 null
     */
    private HoldingChange buyChangeOf(Long holdingId) {
        List<HoldingChange> rows = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getHoldingId, holdingId)
                .eq(HoldingChange::getChangeType, HoldingChangeType.BUY)
                .orderBy(HoldingChange::getId, true));
        for (HoldingChange row : rows) {
            // 更正说明也挂在同一批次上，只有真实交易才是原始买入
            if (changeClassifier.classify(row).isTrade()) {
                return row;
            }
        }
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 撤销某个持仓批次，未卖出时直接作废，已卖出则拒绝并提示改为更正
     *
     * @param request 撤销请求
     * @return 是否成功
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean revokeBatch(HoldingChangeRevokeRequest request) {
        estimateCacheInvalidator.invalidateAfterCommit();
        ThrowUtils.throwIf(request == null || request.getId() == null, HttpsCodeEnum.PARAMS_ERROR,
                "持仓批次主键不能为空");
        Holding holding = holdingMapper.selectOneById(request.getId());
        ThrowUtils.throwIf(holding == null, HttpsCodeEnum.NOT_FOUND_ERROR,
                "持仓批次 " + request.getId() + " 不存在或已撤销");
        BigDecimal sold = soldShares(holding);
        ThrowUtils.throwIf(sold.signum() > 0, HttpsCodeEnum.PARAMS_ERROR,
                "该批次已卖出 " + plain(sold) + " 份，撤销会让卖出口径对不上，请改为更正份额");
        boolean ledgerTrusted = ledgerReplayer.reconciles(holding.getVarietyKey());
        // 撤销说明必须指向原始买入留痕，原始记录本身保留供追溯
        HoldingChange origin = buyChangeOf(holding.getId());
        ThrowUtils.throwIf(origin == null, HttpsCodeEnum.PARAMS_ERROR,
                "这一批次是早期录入、没有对应的买入留痕，无法安全撤销；请改用「更正」把份额改小");
        HoldingChange revocation = new HoldingChange();
        revocation.setVarietyKey(holding.getVarietyKey());
        revocation.setChangeType(HoldingChangeType.SELL);
        revocation.setShares(holding.getShares());
        revocation.setUnitPrice(origin.getUnitPrice() == null ? holding.getCostPrice() : origin.getUnitPrice());
        revocation.setOpenDate(origin.getOpenDate() == null ? holding.getOpenDate() : origin.getOpenDate());
        revocation.setHoldingId(holding.getId());
        revocation.setRecordType(HoldingRecordType.REVOCATION);
        revocation.setSourceType(HoldingSourceType.SYSTEM);
        revocation.setRelatedChangeId(origin.getId());
        revocation.setNote(clipNote("撤销录入错误的批次 " + holding.getId() + "（" + plain(holding.getShares())
                + " 份 @ " + plain(holding.getCostPrice()) + " 元/份，买入 " + holding.getOpenDate() + "）"));
        holdingChangeMapper.insertSelective(revocation);
        // 只有原账本自洽才整只重放，老基金退回逻辑删除单批
        if (ledgerTrusted) {
            ledgerReplayer.rebuildOrFail(holding.getVarietyKey());
        } else {
            holdingMapper.deleteById(holding.getId());
        }
        revocation.setAfterShares(totalShares(holding.getVarietyKey()));
        holdingChangeMapper.update(revocation);
        log.info("持仓批次已撤销 id={} key={} 留痕={}", holding.getId(), holding.getVarietyKey(),
                origin.getId());
        return true;
    }

    /**
     * 更正某笔卖出记录的业务日期与订单净值，只改留痕口径，不重算份额扣减
     *
     * @param request 更正请求
     * @return 是否成功
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateSellChange(HoldingChangeUpdateRequest request) {
        estimateCacheInvalidator.invalidateAfterCommit();
        ThrowUtils.throwIf(request == null || request.getId() == null, HttpsCodeEnum.PARAMS_ERROR,
                "变动记录主键不能为空");
        ThrowUtils.throwIf(request.getTradeDate() == null && request.getUnitPrice() == null
                        && request.getShares() == null,
                HttpsCodeEnum.PARAMS_ERROR, "日期、净值与份额至少填一个");
        HoldingChange change = holdingChangeMapper.selectOneById(request.getId());
        ThrowUtils.throwIf(change == null, HttpsCodeEnum.NOT_FOUND_ERROR,
                "变动记录 " + request.getId() + " 不存在");
        ThrowUtils.throwIf(!changeClassifier.classify(change).isTrade(), HttpsCodeEnum.PARAMS_ERROR,
                "审计说明或待复核记录不能更正，请更正对应的原始交易");
        ThrowUtils.throwIf(request.getTradeDate() != null && request.getTradeDate().isAfter(fundClock.today()),
                HttpsCodeEnum.PARAMS_ERROR, "业务日期不能晚于今天");

        // 买入直接改对应批次，卖出只改留痕口径（份额扣减已发生，重算会重写历史批次归属）
        if (change.getChangeType() == HoldingChangeType.BUY) {
            return updateBuyChange(change, request);
        }
        ThrowUtils.throwIf(request.getShares() != null, HttpsCodeEnum.PARAMS_ERROR,
                "卖出记录的份额不支持在此修改；如需调整请撤销批次后重录");

        LocalDate oldDate = change.getOpenDate();
        BigDecimal oldPrice = change.getUnitPrice();
        if (request.getTradeDate() != null) {
            change.setOpenDate(request.getTradeDate());
        }
        if (request.getUnitPrice() != null && request.getUnitPrice().signum() > 0) {
            change.setUnitPrice(request.getUnitPrice());
        }
        holdingChangeMapper.update(change);
        // 历史是审计记录：就地改留痕口径的同时追加一条说明，改了什么永远可查
        saveChange(change.getVarietyKey(), HoldingChangeType.BUY, change.getShares(), change.getUnitPrice(),
                change.getAfterShares(), change.getOpenDate(),
                "更正卖出记录 " + change.getId() + "：日期 " + oldDate + " → " + change.getOpenDate()
                        + "，净值 " + plain(oldPrice) + " → " + plain(change.getUnitPrice()),
                null, change.getBeforeShares(), null,
                HoldingRecordType.CORRECTION, HoldingSourceType.SYSTEM, change.getId());
        // 卖出日改了，先进先出扣到哪一批也会变，整只基金按日期重放一遍
        if (request.getTradeDate() != null) {
            ledgerReplayer.rebuildIfConsistent(change.getVarietyKey());
        }
        log.info("卖出记录已更正 id={} key={}", change.getId(), change.getVarietyKey());
        return true;
    }

    /**
     * 更正买入记录：同步改对应持仓批次的份额、成本价与建仓日，并追加说明留痕
     *
     * @param change  变动记录
     * @param request 更正请求
     * @return 是否成功
     */
    private boolean updateBuyChange(HoldingChange change, HoldingChangeUpdateRequest request) {
        if (request.getShares() != null) {
            ThrowUtils.throwIf(request.getShares().signum() <= 0, HttpsCodeEnum.PARAMS_ERROR,
                    "份额必须为正数");
            change.setShares(request.getShares());
        }
        if (request.getUnitPrice() != null) {
            ThrowUtils.throwIf(request.getUnitPrice().signum() <= 0, HttpsCodeEnum.PARAMS_ERROR,
                    "成本价必须为正数");
            change.setUnitPrice(request.getUnitPrice());
        }
        if (request.getTradeDate() != null) {
            change.setOpenDate(request.getTradeDate());
        }
        holdingChangeMapper.update(change);
        // 买入对应一个持仓批次，批次必须同步改，否则总览与历史会对不上；updateBatch 自带更正留痕
        if (change.getHoldingId() != null) {
            Holding holding = holdingMapper.selectOneById(change.getHoldingId());
            if (holding != null) {
                LocalDate date = request.getTradeDate() != null ? request.getTradeDate()
                        : holding.getOpenDate();
                HoldingBatchUpdateRequest batch = new HoldingBatchUpdateRequest();
                batch.setId(holding.getId());
                batch.setShares(change.getShares());
                batch.setCostPrice(change.getUnitPrice());
                batch.setOpenDate(date);
                updateBatch(batch);
            }
        }
        log.info("买入记录已更正 id={} key={}", change.getId(), change.getVarietyKey());
        return true;
    }

    /**
     * 删除一条变动记录：买入同时删掉对应批次，卖出拒绝删除以免份额账目错乱
     *
     * @param request 删除请求
     * @return 是否成功
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteChange(HoldingChangeRevokeRequest request) {
        estimateCacheInvalidator.invalidateAfterCommit();
        ThrowUtils.throwIf(request == null || request.getId() == null, HttpsCodeEnum.PARAMS_ERROR,
                "变动记录主键不能为空");
        HoldingChange change = holdingChangeMapper.selectOneById(request.getId());
        ThrowUtils.throwIf(change == null, HttpsCodeEnum.NOT_FOUND_ERROR,
                "变动记录 " + request.getId() + " 不存在");
        ThrowUtils.throwIf(!changeClassifier.classify(change).isTrade(), HttpsCodeEnum.PARAMS_ERROR,
                "审计说明或待复核记录不能删除，请操作对应的原始交易");
        // 卖出已经按 FIFO 扣减过批次，直接删记录会让份额对不上，必须走撤销批次
        ThrowUtils.throwIf(change.getChangeType() == HoldingChangeType.SELL,
                HttpsCodeEnum.PARAMS_ERROR,
                "卖出记录不支持直接删除；请到「改批次」里撤销对应批次，或先撤掉后续卖出再改");

        if (change.getHoldingId() != null) {
            // 买入对应一个批次，删掉留痕后按日期重放，批次自然一起消失
            Holding holding = holdingMapper.selectOneById(change.getHoldingId());
            if (holding != null) {
                ThrowUtils.throwIf(soldShares(holding).signum() > 0, HttpsCodeEnum.PARAMS_ERROR,
                        "该买入已被卖出扣减过，不能删除；请先撤掉后续卖出");
            }
        }
        holdingChangeMapper.deleteById(change.getId());
        // 对得上的账本整只重放；老基金退回按主键删掉对应批次
        if (!ledgerReplayer.rebuildIfConsistent(change.getVarietyKey())
                && change.getHoldingId() != null) {
            holdingMapper.deleteById(change.getHoldingId());
        }
        log.info("变动记录已删除 id={} key={} 类型={}", change.getId(), change.getVarietyKey(),
                change.getChangeType());
        return true;
    }

    /**
     * 基金转换，同一事务内先按先进先出卖出、再买入转入品种，任一步失败整笔回滚
     *
     * @param request 转换请求
     * @return 转出与转入的变动后状态
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public HoldingConvertVO convert(HoldingConvertRequest request) {
        estimateCacheInvalidator.invalidateAfterCommit();
        ThrowUtils.throwIf(request == null, HttpsCodeEnum.PARAMS_ERROR);
        String fromKey = trimKey(request.getFromVarietyKey());
        String toKey = trimKey(request.getToVarietyKey());
        ThrowUtils.throwIf(fromKey == null || toKey == null, HttpsCodeEnum.PARAMS_ERROR,
                "转出与转入品种都必须指定");
        // 同一只基金自己转自己没有意义，且会让 FIFO 扣减与新增互相干扰
        ThrowUtils.throwIf(fromKey.equals(toKey), HttpsCodeEnum.PARAMS_ERROR,
                "转出与转入不能是同一只基金");
        ThrowUtils.throwIf(request.getShares() == null || request.getShares().signum() <= 0,
                HttpsCodeEnum.PARAMS_ERROR, "转出份额必须为正数");
        ThrowUtils.throwIf(request.getToShares() == null || request.getToShares().signum() <= 0,
                HttpsCodeEnum.PARAMS_ERROR, "转入份额必须为正数");
        ThrowUtils.throwIf(request.getToCostPrice() == null || request.getToCostPrice().signum() <= 0,
                HttpsCodeEnum.PARAMS_ERROR, "转入成本价必须为正数");

        Variety toVariety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, toKey));
        ThrowUtils.throwIf(toVariety == null, HttpsCodeEnum.PARAMS_ERROR,
                "品种 " + toKey + " 尚未注册，请先通过代码消歧确认身份");
        ThrowUtils.throwIf(!Boolean.TRUE.equals(toVariety.getConfirmed()), HttpsCodeEnum.PARAMS_ERROR,
                "品种 " + toKey + " 类型待确认，请先指定类型再转入");

        HoldingSellRequest sellRequest = new HoldingSellRequest();
        sellRequest.setVarietyKey(fromKey);
        sellRequest.setShares(request.getShares());
        sellRequest.setTradeDate(request.getOpenDate());
        sell(sellRequest);

        HoldingBuyRequest buyRequest = new HoldingBuyRequest();
        buyRequest.setVarietyKey(toKey);
        buyRequest.setShares(request.getToShares());
        buyRequest.setCostPrice(request.getToCostPrice());
        buyRequest.setOpenDate(request.getOpenDate());
        // 转换只留一条买入痕迹，备注写明来源，读历史时能一眼看出这笔是转换来的
        doBuy(buyRequest, "基金转换转入：由 " + fromKey + " 转出 " + plain(request.getShares()) + " 份");

        HoldingConvertVO vo = new HoldingConvertVO();
        vo.setFromVariety(rowOf(fromKey));
        vo.setToVariety(rowOf(toKey));
        vo.setOutCount(1);
        vo.setInCount(1);
        vo.setNote("已从 " + fromKey + " 转出 " + plain(request.getShares()) + " 份，转入 "
                + toVariety.getVarietyName() + " " + plain(request.getToShares()) + " 份");
        log.info("基金转换 from={} to={} out={} in={}", fromKey, toKey,
                request.getShares(), request.getToShares());
        return vo;
    }

    /**
     * 取单个品种的总览行，供转换结果回显
     *
     * @param varietyKey 品种业务主键
     * @return 聚合行，无持有中持仓时只带出份额为 0 的空行
     */
    private HoldingVarietyVO rowOf(String varietyKey) {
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
    @Override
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
        List<HoldingChange> trades = changes.stream()
                .filter(change -> changeClassifier.classify(change).isTrade())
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
    @Override
    public List<HoldingChangeVO> listChanges(HoldingChangeQueryRequest request) {
        HoldingChangeQueryRequest query = request == null ? new HoldingChangeQueryRequest() : request;
        int limit = query.getLimit() == null || query.getLimit() <= 0 ? DEFAULT_CHANGE_LIMIT : query.getLimit();
        List<HoldingChange> rows = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, query.getVarietyKey(), query.getVarietyKey() != null)
                .eq(HoldingChange::getChangeType, query.getChangeType(), query.getChangeType() != null)
                .orderBy(HoldingChange::getId, false)
                .limit(limit));
        List<HoldingChangeVO> result = BeanUtil.copyToList(rows, HoldingChangeVO.class);
        for (int i = 0; i < rows.size(); i++) {
            HoldingChangeClassifier.Classification classification = changeClassifier.classify(rows.get(i));
            HoldingChangeVO vo = result.get(i);
            vo.setRecordType(classification.recordType());
            vo.setSourceType(classification.sourceType());
            vo.setRelatedChangeId(classification.relatedChangeId());
            vo.setNeedsReview(classification.needsReview());
        }
        fillVarietyNames(result);
        return result;
    }

    /**
     * 持仓总览，按品种聚合、带出名称与最新价并汇总市值与当日收益
     *
     * @return 总览视图
     */
    @Override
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
    @Override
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
            refreshThrottled(fundCode);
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
     * 按节流刷新净值增量，同一基金 30 分钟最多拉一次，失败也不反复重试
     *
     * @param fundCode 6 位基金代码
     */
    private void refreshThrottled(String fundCode) {
        LocalDateTime now = fundClock.now();
        LocalDateTime next = syncThrottle.get(fundCode);
        if (next != null && next.isAfter(now)) {
            return;
        }
        syncThrottle.put(fundCode, now.plusMinutes(SYNC_THROTTLE_MINUTES));
        int added = fundSnapshotService.refreshNetWorth(fundCode);
        if (added >= 0) {
            log.info("持仓总览刷新净值 code={} 新增 {} 条", fundCode, added);
        }
        // 清掉过期节流项，避免长期驻留
        syncThrottle.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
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

    /**
     * 统计某个批次已被卖出的份额，已卖出则不允许撤销
     *
     * @param holding 持仓批次
     * @return 已卖出份额，无法判定时抛业务异常
     */
    private BigDecimal soldShares(Holding holding) {
        List<HoldingChange> changes = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getHoldingId, holding.getId())
                .eq(HoldingChange::getChangeType, HoldingChangeType.BUY)
                .orderBy(HoldingChange::getId, true));
        HoldingChange original = changes.stream()
                .filter(change -> changeClassifier.classify(change).isTrade())
                .findFirst().orElse(null);
        if (original != null && original.getShares() != null) {
            // 买入留痕的份额就是该批次最初的份额，卖出会就地扣减 holding.shares
            return original.getShares().subtract(holding.getShares()).max(BigDecimal.ZERO);
        }
        // 老批次没有买入留痕：只有在该品种从未卖出过时才能确认这批没被扣减
        List<HoldingChange> sells = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, holding.getVarietyKey())
                .eq(HoldingChange::getChangeType, HoldingChangeType.SELL));
        if (sells.stream().anyMatch(change -> changeClassifier.classify(change).isTrade())) {
            throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR,
                    "该品种已有卖出记录，但这一批次是早期录入、无法确认是否被扣减，请改用「更正」修改份额与成本");
        }
        return BigDecimal.ZERO;
    }

    /**
     * 写入一条带结构化用途与来源的变动历史
     *
     * @param varietyKey      品种业务主键
     * @param type            变动类型
     * @param shares          变动份额
     * @param unitPrice       成交单价
     * @param after           变动后合计份额
     * @param openDate        业务日期
     * @param note            展示备注
     * @param holdingId       对应的持仓批次主键，可为空
     * @param beforeShares    卖出前的合计份额，买入传 null
     * @param tradeNo         来源交易号，手工录入传 null
     * @param recordType      记录用途
     * @param sourceType      来源渠道
     * @param relatedChangeId 审计说明指向的原始留痕主键，可为空
     */
    private void saveChange(String varietyKey, HoldingChangeType type, BigDecimal shares, BigDecimal unitPrice,
                            BigDecimal after, LocalDate openDate, String note, Long holdingId,
                            BigDecimal beforeShares, String tradeNo, HoldingRecordType recordType,
                            HoldingSourceType sourceType, Long relatedChangeId) {
        HoldingChange change = new HoldingChange();
        change.setTradeNo(tradeNo == null || tradeNo.isBlank() ? null : tradeNo.strip());
        change.setVarietyKey(varietyKey);
        change.setChangeType(type);
        change.setShares(shares);
        change.setUnitPrice(unitPrice);
        change.setAfterShares(after);
        change.setOpenDate(openDate);
        change.setNote(clipNote(note));
        change.setHoldingId(holdingId);
        change.setBeforeShares(beforeShares);
        change.setRecordType(recordType);
        change.setSourceType(sourceType);
        change.setRelatedChangeId(relatedChangeId);
        holdingChangeMapper.insertSelective(change);
    }

    /**
     * 按交易号判断真实交易的来源渠道
     *
     * @param tradeNo 来源交易号
     * @return 有交易号视为支付宝导入，否则为手工录入
     */
    private HoldingSourceType sourceTypeOf(String tradeNo) {
        return tradeNo == null || tradeNo.isBlank() ? HoldingSourceType.MANUAL : HoldingSourceType.ALIPAY_IMPORT;
    }

    /**
     * 截断备注到列宽以内，超长时保留前半段，避免整批导入被数据库拒绝
     *
     * <p>转换转出的备注会拼上扣减明细，多笔卖出叠起来能超过 255 字符；
     * 备注是留痕信息，截断比让整笔交易失败更可取。</p>
     *
     * @param note 原始备注
     * @return 截断后的备注
     */
    private String clipNote(String note) {
        if (note == null || note.length() <= NOTE_MAX_LENGTH) {
            return note;
        }
        // 留一位给省略号，让人知道这里被截过
        return note.substring(0, NOTE_MAX_LENGTH - 1) + "…";
    }

    /**
     * 汇总某品种持有中份额
     *
     * @param varietyKey 品种业务主键
     * @return 合计份额
     */
    private BigDecimal totalShares(String varietyKey) {
        return holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getVarietyKey, varietyKey)
                .eq(Holding::getStatus, HoldingStatus.HOLDING)).stream()
                .map(Holding::getShares)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * 单品种查询条件
     *
     * @param varietyKey 品种业务主键
     * @return 查询请求
     */
    private HoldingQueryRequest byVariety(String varietyKey) {
        HoldingQueryRequest query = new HoldingQueryRequest();
        query.setVarietyKey(varietyKey);
        return query;
    }

    /**
     * 去空白并规范化品种主键
     *
     * @param varietyKey 原始主键
     * @return 规范化结果，空白返回 null
     */
    private String trimKey(String varietyKey) {
        if (varietyKey == null || varietyKey.isBlank()) {
            return null;
        }
        return varietyKey.trim();
    }

    /**
     * 数值转纯文本，去掉科学计数
     *
     * @param value 数值
     * @return 文本
     */
    private String plain(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    /**
     * 判断卖出量与持有量是否只差舍入零头，残渣不超过 0.5 份即视为清仓
     *
     * <p>每笔 金额÷净值 各自取两位小数，几十笔累加后必然差几分之一份。
     * 支付宝的份额本身就是两位小数，0.5 份以内的残值只可能是舍入产物，
     * 不是真实持仓，留着会让清仓的基金永远挂着一点余额。</p>
     *
     * @param sellShares 计划卖出份额
     * @param available  当前持有份额
     * @return 视为清仓返回 true
     */
    private boolean withinRoundingGap(BigDecimal sellShares, BigDecimal available) {
        if (sellShares == null || available == null || available.signum() <= 0) {
            return false;
        }
        if (sellShares.compareTo(available) > 0) {
            return false;
        }
        BigDecimal gap = available.subtract(sellShares);
        // 残渣不超过 0.5 份，且占持有量不到百分之一
        BigDecimal ratio = gap.divide(available, 6, RoundingMode.HALF_UP);
        return gap.compareTo(new BigDecimal("0.5")) <= 0
                && ratio.compareTo(new BigDecimal("0.01")) <= 0;
    }

    /**
     * 最新价的内部载体
     */
    private record LatestPrice(BigDecimal value, LocalDate date, String source, BigDecimal changePercent,
                               BigDecimal accumulated) {
    }
}
