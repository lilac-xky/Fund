package com.lilac.domain;

import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.ledger.HoldingLedgerReplayer;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.VarietyType;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.VarietyMapper;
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
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 老留痕缺少业务日期的回归：回放要能补齐日期，不能让插入撞上 holding.openDate 的非空约束
 */
@SpringBootTest
@Transactional
class HoldingLedgerLegacyDateTest {

    /**
     * 老数据测试品种
     */
    private static final String KEY = "OF:999931";

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private VarietyMapper varietyMapper;

    @Autowired
    private HoldingChangeMapper holdingChangeMapper;

    @Autowired
    private HoldingLedgerReplayer replayer;

    /**
     * 准备品种
     */
    @BeforeEach
    void setUp() {
        if (varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, KEY)) != null) {
            return;
        }
        Variety variety = new Variety();
        variety.setVarietyKey(KEY);
        variety.setVarietyCode("999931");
        variety.setVarietyName("老留痕测试基金C");
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }

    /**
     * openDate 为空的买入留痕不影响回放，补齐后能正常重建批次
     */
    @Test
    @DisplayName("留痕 openDate 为空时按录入日回放并补齐")
    void nullOpenDateFallsBackToCreateTime() {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setShares(new BigDecimal("5.98"));
        buy.setCostPrice(new BigDecimal("3.3445"));
        buy.setOpenDate(LocalDate.of(2026, 10, 29));
        holdingService.buy(buy);

        // 模拟老数据：业务日期与批次主键都为空
        for (HoldingChange change : holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)
                .eq(HoldingChange::getChangeType, HoldingChangeType.BUY))) {
            change.setOpenDate(null);
            change.setHoldingId(null);
            change.setCreateTime(LocalDateTime.of(2026, 10, 29, 17, 49, 51));
            holdingChangeMapper.update(change);
        }

        // 回放必须能给出日期，否则插入 holding 会撞非空约束
        var events = replayer.events(KEY);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).date()).isEqualTo(LocalDate.of(2026, 10, 29));

        var outcome = replayer.replay(events);
        assertThat(outcome.conflict()).isNull();
        replayer.rebuild(KEY, outcome);

        assertThat(holdingService.summaryOf(KEY).getTotalShares()).isEqualByComparingTo("5.98");
    }

    /**
     * 老留痕补齐后还能继续卖出，不会因为批次无日期而失败
     */
    @Test
    @DisplayName("老留痕重建后可以继续卖出")
    void sellWorksAfterLegacyRebuild() {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setShares(new BigDecimal("10.00"));
        buy.setCostPrice(new BigDecimal("2.0000"));
        buy.setOpenDate(LocalDate.of(2026, 10, 29));
        holdingService.buy(buy);

        for (HoldingChange change : holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY))) {
            change.setOpenDate(null);
            change.setHoldingId(null);
            change.setCreateTime(LocalDateTime.of(2026, 10, 29, 17, 49, 51));
            holdingChangeMapper.update(change);
        }

        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("4.00"));
        sell.setTradeDate(LocalDate.of(2026, 11, 10));
        holdingService.sell(sell);

        assertThat(holdingService.summaryOf(KEY).getTotalShares()).isEqualByComparingTo("6.00");
    }
}
