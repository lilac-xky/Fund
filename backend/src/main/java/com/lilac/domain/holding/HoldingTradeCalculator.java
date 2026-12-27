package com.lilac.domain.holding;

import com.lilac.adapter.model.FundNetWorthPoint;
import com.lilac.config.FundClock;
import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.Variety;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundNetWorthService;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

/**
 * 持仓成交计算器，负责买卖份额换算、净值匹配与超卖容差，不写持仓账本
 */
@Slf4j
@Component
public class HoldingTradeCalculator {

    private static final int PRICE_SCALE = 4;
    private static final int MONEY_SCALE = 2;
    private static final BigDecimal SHORTFALL_TOLERANCE = new BigDecimal("0.03");
    private static final int NET_WORTH_SEARCH_BACK_DAYS = 10;
    private static final int NET_WORTH_SEARCH_AHEAD_DAYS = 5;

    @Resource
    private VarietyMapper varietyMapper;

    @Resource
    private FundNetWorthService fundNetWorthService;

    @Resource
    private FundClock fundClock;

    @Resource
    private HoldingNetWorthRefresher netWorthRefresher;

    /**
     * 解析买入的份额与成本价：手填份额以手填为准，只有金额时按当日或之前最近净值折算
     *
     * @param variety  品种
     * @param request  买入请求
     * @param openDate 建仓日期
     * @return 份额、成本价与实际计价日，净值取不到且无法拉取时为 null
     */
    public BuyFigure resolveBuyFigure(Variety variety, HoldingBuyRequest request, LocalDate openDate) {
        if (request.getShares() != null && request.getShares().signum() > 0
                && request.getCostPrice() != null && request.getCostPrice().signum() > 0) {
            return new BuyFigure(request.getShares(), request.getCostPrice(), null);
        }
        if (request.getAmount() == null || request.getAmount().signum() <= 0) {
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
        if (request.getShares() != null && request.getShares().signum() > 0) {
            return new BuyFigure(request.getShares(), request.getAmount()
                    .divide(request.getShares(), PRICE_SCALE, RoundingMode.HALF_UP),
                    pricedDate(point, openDate));
        }
        BigDecimal shares = request.getAmount().divide(point.getUnitNetWorth(), 2, RoundingMode.HALF_UP);
        return new BuyFigure(shares, point.getUnitNetWorth(), pricedDate(point, openDate));
    }

    /**
     * 拼「取不到净值」的可读原因，区分基金当时尚未成立与纯粹缺数据
     *
     * @param variety  品种
     * @param openDate 建仓日期
     * @return 原因
     */
    public String noNetWorthReason(Variety variety, LocalDate openDate) {
        LocalDate earliest = variety == null || variety.getVarietyCode() == null
                ? null : fundNetWorthService.earliestDate(variety.getVarietyCode());
        if (earliest != null && earliest.isAfter(openDate)) {
            return "该基金净值自 " + earliest + " 起才有（多为新基金成立日），" + openDate
                    + " 尚未成立，无法按金额折算；请确认这笔的确认日，或手填份额与成本价";
        }
        return "库内没有 " + openDate + " 当日或之前的净值，无法按金额折算；"
                + "请打开一次持仓总览拉取净值，或直接手填份额与成本价";
    }

    /**
     * 解析卖出份额：手填份额优先，只有金额时在成交日附近反解出「回乘金额对得上」的净值日
     *
     * @param request    卖出请求
     * @param varietyKey 品种业务主键
     * @return 份额，无法确定返回 null
     */
    public BigDecimal resolveSellShares(HoldingSellRequest request, String varietyKey) {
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
            return fallbackByNetWorth(request, variety, tradeDate);
        }
        NavMatch match = matchNav(request.getAmount(), window, tradeDate);
        if (match == null) {
            return fallbackByNetWorth(request, variety, tradeDate);
        }
        request.setUnitPrice(match.netWorth());
        log.info("卖出净值日反解 varietyKey={} 账单日={} 成交净值日={} 净值={}", varietyKey, tradeDate,
                match.date(), plain(match.netWorth()));
        return match.shares();
    }

    /**
     * 取买入计价用的净值点：建仓日早于净值首日时按成立日净值折算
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
        List<FundNetWorthPoint> head = fundNetWorthService.listRange(variety.getVarietyCode(), null, openDate.plusDays(30));
        if (head.isEmpty()) {
            return null;
        }
        FundNetWorthPoint first = head.get(0);
        return first.getNetWorthDate() != null && first.getNetWorthDate().isAfter(openDate) ? first : null;
    }

    /**
     * 取实际计价日：净值日晚于确认日说明基金当时还没成立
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
        netWorthRefresher.refreshThrottled(code);
        points = fundNetWorthService.listRange(code, openDate.minusDays(30), openDate);
        return points.isEmpty() ? null : points.get(points.size() - 1);
    }

    /**
     * 用成交日附近最近净值兜底反算份额与净值
     *
     * @param request   卖出请求
     * @param variety   品种
     * @param tradeDate 成交日
     * @return 份额，无法计算返回 null
     */
    private BigDecimal fallbackByNetWorth(HoldingSellRequest request, Variety variety, LocalDate tradeDate) {
        FundNetWorthPoint point = netWorthOnOrBefore(variety, tradeDate);
        if (point == null || point.getUnitNetWorth() == null || point.getUnitNetWorth().signum() <= 0) {
            return null;
        }
        request.setUnitPrice(point.getUnitNetWorth());
        return request.getAmount().divide(point.getUnitNetWorth(), 2, RoundingMode.HALF_UP);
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
     * 数值转可读文本，供日志与规则说明
     *
     * @param value 数值
     * @return 文本
     */
    private String plain(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    /**
     * 买入份额、成本价与实际计价日
     */
    public record BuyFigure(BigDecimal shares, BigDecimal costPrice, LocalDate openDate) {
    }

    /**
     * 卖出净值反解结果
     */
    private record NavMatch(LocalDate date, BigDecimal netWorth, BigDecimal shares) {
    }
}
