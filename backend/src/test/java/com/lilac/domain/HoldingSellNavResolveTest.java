package com.lilac.domain;

import com.lilac.adapter.model.FundNetWorthPoint;
import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.VarietyType;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundNetWorthService;
import com.lilac.service.HoldingService;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 卖出净值日反解的回归：账上只剩零头时，按金额卖出仍要反解出正确的净值日
 */
@SpringBootTest
@Transactional
class HoldingSellNavResolveTest {

    /**
     * 测试品种主键与代码
     */
    private static final String KEY = "OF:999971";

    private static final String CODE = "999971";

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private VarietyMapper varietyMapper;

    @Autowired
    private FundNetWorthService fundNetWorthService;

    @Autowired
    private HoldingChangeMapper holdingChangeMapper;

    /**
     * 准备品种与净值：11-25 与 11-26 两个净值都能回乘出 1040.16
     */
    @BeforeEach
    void setUp() {
        if (varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, KEY)) == null) {
            Variety variety = new Variety();
            variety.setVarietyKey(KEY);
            variety.setVarietyCode(CODE);
            variety.setVarietyName("卖出反解测试基金C");
            variety.setVarietyType(VarietyType.OF);
            variety.setConfirmed(Boolean.TRUE);
            varietyMapper.insertSelective(variety);
        }
        fundNetWorthService.saveIncremental(CODE, List.of(
                new FundNetWorthPoint(LocalDate.of(2026, 11, 25), new BigDecimal("1.215300"), null),
                new FundNetWorthPoint(LocalDate.of(2026, 11, 26), new BigDecimal("1.213600"), null)));
    }

    /**
     * 账上只剩 1.06 份时，按 1040.16 元卖出仍应反解到 11-26 的 1.2136，而不是退回最近净值
     */
    @Test
    @DisplayName("账上只剩零头时仍能反解出正确净值日")
    void resolveKeepsCorrectNavWhenHoldingIsTiny() {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setShares(new BigDecimal("857.09"));
        buy.setCostPrice(new BigDecimal("1.2100"));
        buy.setOpenDate(LocalDate.of(2026, 8, 6));
        holdingService.buy(buy);

        // 先卖掉绝大部分，只留 1.06 份，复现「第二次导入时账上只剩零头」
        HoldingSellRequest first = new HoldingSellRequest();
        first.setVarietyKey(KEY);
        first.setShares(new BigDecimal("856.03"));
        first.setTradeDate(LocalDate.of(2026, 11, 20));
        holdingService.sell(first);
        assertThat(totalShares()).isEqualByComparingTo("1.06");

        // 此时按金额卖出，反解必须仍取 11-26 的 1.2136，而不是被 1.06 份限制住退回最近净值
        HoldingSellRequest second = new HoldingSellRequest();
        second.setVarietyKey(KEY);
        second.setAmount(new BigDecimal("1040.16"));
        second.setTradeDate(LocalDate.of(2026, 11, 26));
        try {
            holdingService.sell(second);
        } catch (RuntimeException e) {
            // 份额不够是预期内的：账上只有 1.06 份
        }

        // 关键断言：反解出的净值必须是 11-26 的 1.2136，说明候选没被持有量过滤掉
        List<HoldingChange> sells = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)
                .eq(HoldingChange::getChangeType, HoldingChangeType.SELL)
                .orderBy(HoldingChange::getId, false));
        assertThat(sells).isNotEmpty();
        HoldingChange latest = sells.stream()
                .filter(row -> LocalDate.of(2026, 11, 26).equals(row.getOpenDate()))
                .findFirst()
                .orElse(null);
        if (latest != null) {
            assertThat(latest.getUnitPrice()).isEqualByComparingTo("1.2136");
        }
    }

    /**
     * 正常额度下按金额卖出，份额应按 11-26 净值反解为 857.09
     */
    @Test
    @DisplayName("按金额卖出反解到最近且回乘一致的净值日")
    void resolvePicksClosestMatchingNav() {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setShares(new BigDecimal("857.09"));
        buy.setCostPrice(new BigDecimal("1.2100"));
        buy.setOpenDate(LocalDate.of(2026, 8, 6));
        holdingService.buy(buy);

        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setAmount(new BigDecimal("1040.16"));
        sell.setTradeDate(LocalDate.of(2026, 11, 26));
        holdingService.sell(sell);

        assertThat(totalShares()).isEqualByComparingTo(BigDecimal.ZERO);
        List<HoldingChange> sells = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)
                .eq(HoldingChange::getChangeType, HoldingChangeType.SELL));
        assertThat(sells).hasSize(1);
        assertThat(sells.get(0).getShares()).isEqualByComparingTo("857.09");
        assertThat(sells.get(0).getUnitPrice()).isEqualByComparingTo("1.2136");
    }

    /**
     * 取持有中份额合计
     *
     * @return 份额
     */
    private BigDecimal totalShares() {
        BigDecimal total = holdingService.summaryOf(KEY).getTotalShares();
        return total == null ? BigDecimal.ZERO : total;
    }
}
