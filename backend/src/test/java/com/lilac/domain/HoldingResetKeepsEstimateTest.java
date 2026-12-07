package com.lilac.domain;

import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.entity.EstimateError;
import com.lilac.domain.entity.Variety;
import com.lilac.enums.VarietyType;
import com.lilac.mapper.EstimateErrorMapper;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.HoldingMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.HoldingService;
import com.lilac.service.VarietyService;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 清空重录的回归：默认只清持仓与变动，复盘数据必须留下
 */
@SpringBootTest
@Transactional
class HoldingResetKeepsEstimateTest {

    /**
     * 测试品种主键
     */
    private static final String KEY = "OF:999961";

    @Autowired
    private VarietyService varietyService;

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private VarietyMapper varietyMapper;

    @Autowired
    private HoldingMapper holdingMapper;

    @Autowired
    private HoldingChangeMapper holdingChangeMapper;

    @Autowired
    private EstimateErrorMapper estimateErrorMapper;

    /**
     * 准备品种，并塞一条误差历史当作「几十天的复盘成果」
     */
    @BeforeEach
    void setUp() {
        if (varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, KEY)) == null) {
            Variety variety = new Variety();
            variety.setVarietyKey(KEY);
            variety.setVarietyCode("999961");
            variety.setVarietyName("清空保留复盘测试基金C");
            variety.setVarietyType(VarietyType.OF);
            variety.setConfirmed(Boolean.TRUE);
            varietyMapper.insertSelective(variety);
        }
        EstimateError error = new EstimateError();
        error.setVarietyKey(KEY);
        error.setTradeDate(LocalDate.of(2026, 12, 1));
        error.setActualChange(new BigDecimal("0.50"));
        error.setOverThreshold(Boolean.FALSE);
        estimateErrorMapper.insertSelective(error);
    }

    /**
     * 默认重置只清持仓与变动，误差历史必须还在
     */
    @Test
    @DisplayName("默认重置保留误差历史")
    void resetKeepsEstimateByDefault() {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setShares(new BigDecimal("100.00"));
        buy.setCostPrice(new BigDecimal("1.2000"));
        buy.setOpenDate(LocalDate.of(2026, 11, 1));
        holdingService.buy(buy);
        assertThat(holdingService.summaryOf(KEY).getTotalShares()).isEqualByComparingTo("100.00");

        String note = varietyService.resetVariety(KEY, false);

        assertThat(holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(com.lilac.domain.entity.Holding::getVarietyKey, KEY))).isEmpty();
        assertThat(holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(com.lilac.domain.entity.HoldingChange::getVarietyKey, KEY))).isEmpty();
        // 复盘数据不动，说明文字也要点明
        assertThat(estimateErrorMapper.selectListByQuery(QueryWrapper.create()
                .eq(EstimateError::getVarietyKey, KEY))).hasSize(1);
        assertThat(note).contains("复盘数据不受影响");
    }

    /**
     * 显式要求时才会连误差历史一起清
     */
    @Test
    @DisplayName("显式要求时才清误差历史")
    void resetClearsEstimateOnlyWhenAsked() {
        varietyService.resetVariety(KEY, true);

        assertThat(estimateErrorMapper.selectListByQuery(QueryWrapper.create()
                .eq(EstimateError::getVarietyKey, KEY))).isEmpty();
    }
}
