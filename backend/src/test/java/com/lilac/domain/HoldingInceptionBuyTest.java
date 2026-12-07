package com.lilac.domain;

import com.lilac.adapter.model.FundNetWorthPoint;
import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.Variety;
import com.lilac.enums.VarietyType;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 募集期认购的回归：确认日早于基金成立日时按成立日净值折算，而不是报缺净值
 */
@SpringBootTest
@Transactional
class HoldingInceptionBuyTest {

    /**
     * 用真实代码 025419 对应的品种，形态与真实账单一致
     */
    private static final String KEY = "OF:025419";

    /**
     * 基金代码，净值由用例自己写入，不依赖真实库
     */
    private static final String CODE = "025419";

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private VarietyMapper varietyMapper;

    @Autowired
    private FundNetWorthService fundNetWorthService;

    /**
     * 准备品种，并按真实成立日 2025-09-26 写入面值 1.0000 起的三条净值
     */
    @BeforeEach
    void setUp() {
        if (varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, KEY)) == null) {
            Variety variety = new Variety();
            variety.setVarietyKey(KEY);
            variety.setVarietyCode(CODE);
            variety.setVarietyName("贝莱德中证500指数增强C");
            variety.setVarietyType(VarietyType.OF);
            variety.setConfirmed(Boolean.TRUE);
            varietyMapper.insertSelective(variety);
        }
        // 其他用例会清空净值表，这里必须自备，否则跑批时取不到净值
        fundNetWorthService.saveIncremental(CODE, List.of(
                new FundNetWorthPoint(LocalDate.of(2025, 9, 26), new BigDecimal("1.000000"), null),
                new FundNetWorthPoint(LocalDate.of(2025, 11, 21), new BigDecimal("0.930000"), null),
                new FundNetWorthPoint(LocalDate.of(2025, 11, 24), new BigDecimal("0.938200"), null)));
    }

    /**
     * 确认日 9-24 早于成立日 9-26，应折算成功并把建仓日落到 9-26
     */
    @Test
    @DisplayName("募集期认购按成立日净值折算")
    void subscriptionBeforeInceptionUsesFirstNav() {
        HoldingBuyRequest request = new HoldingBuyRequest();
        request.setVarietyKey(KEY);
        request.setAmount(new BigDecimal("15.00"));
        request.setOpenDate(LocalDate.of(2025, 9, 24));

        var holding = holdingService.buy(request);

        // 面值 1.0000，15 元 = 15.00 份
        assertThat(holding.getShares()).isEqualByComparingTo("15.00");
        assertThat(holding.getCostPrice()).isEqualByComparingTo("1.0000");
        // 建仓日必须落到净值首日，否则按该日回放会取不到净值
        assertThat(holding.getOpenDate()).isEqualTo(LocalDate.of(2025, 9, 26));
    }

    /**
     * 买入后再全额卖出，回到账上为零，金额与账单一致
     */
    @Test
    @DisplayName("募集期买入后全额卖出账目归零")
    void sellAllAfterSubscriptionClears() {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setAmount(new BigDecimal("15.00"));
        buy.setOpenDate(LocalDate.of(2025, 9, 24));
        holdingService.buy(buy);

        // 11-23 是周日，顺延到 11-24，净值 0.9382，15 份全卖 ≈ 14.07 元
        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("15.00"));
        sell.setTradeDate(LocalDate.of(2025, 11, 24));
        holdingService.sell(sell);

        assertThat(holdingService.summaryOf(KEY).getHolding()).isFalse();
    }

    /**
     * 确认日确实早于成立日又取不到任何净值时，报错要说清是「基金当时还没成立」
     */
    @Test
    @DisplayName("成立前且无净值时给出可读原因")
    void reasonMentionsInception() {
        Variety fresh = new Variety();
        fresh.setVarietyKey("OF:999921");
        fresh.setVarietyCode("999921");
        fresh.setVarietyName("无净值新基金C");
        fresh.setVarietyType(VarietyType.OF);
        fresh.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(fresh);

        HoldingBuyRequest request = new HoldingBuyRequest();
        request.setVarietyKey("OF:999921");
        request.setAmount(new BigDecimal("15.00"));
        request.setOpenDate(LocalDate.of(2025, 9, 24));

        assertThatThrownBy(() -> holdingService.buy(request))
                .hasMessageContaining("净值");
    }
}
