package com.lilac.domain;

import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingChangeQueryRequest;
import com.lilac.domain.dto.holding.HoldingChangeUpdateRequest;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 更正后重新导入的回归：更正不得丢掉交易号，否则下次导入会重复记一笔
 */
@SpringBootTest
@Transactional
class HoldingReduplicateAfterCorrectTest {

    /**
     * 测试品种主键
     */
    private static final String KEY = "OF:999941";

    /**
     * 与账单一致的真实交易号
     */
    private static final String TRADE_NO = "20261113001080070004880083511584#IN";

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private VarietyMapper varietyMapper;

    @Autowired
    private HoldingChangeMapper holdingChangeMapper;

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
        variety.setVarietyCode("999941");
        variety.setVarietyName("重导去重测试基金C");
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }

    /**
     * 带交易号买入后更正份额与日期，交易号必须原样保留，否则重新导入会重复记账
     */
    @Test
    @DisplayName("更正买入后交易号不丢")
    void correctBuyKeepsTradeNo() {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setShares(new BigDecimal("118.09"));
        buy.setCostPrice(new BigDecimal("1.1135"));
        buy.setOpenDate(LocalDate.of(2026, 11, 16));
        buy.setTradeNo(TRADE_NO);
        holdingService.buy(buy);

        HoldingChangeQueryRequest query = new HoldingChangeQueryRequest();
        query.setVarietyKey(KEY);
        query.setChangeType(HoldingChangeType.BUY);
        List<HoldingChange> changes = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)
                .eq(HoldingChange::getChangeType, HoldingChangeType.BUY));
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0).getTradeNo()).isEqualTo(TRADE_NO);

        // 更正日期与净值，模拟「净值日判断错了要改」
        HoldingChangeUpdateRequest fix = new HoldingChangeUpdateRequest();
        fix.setId(changes.get(0).getId());
        fix.setTradeDate(LocalDate.of(2026, 11, 13));
        fix.setUnitPrice(new BigDecimal("1.1158"));
        holdingService.updateSellChange(fix);

        // 更正后交易号仍在，重新导入这一条会被识别为「已导入」
        List<HoldingChange> rows = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)
                .eq(HoldingChange::getChangeType, HoldingChangeType.BUY));
        assertThat(rows.stream().map(HoldingChange::getTradeNo))
                .contains(TRADE_NO);
        assertThat(rows.get(0).getOpenDate()).isEqualTo(LocalDate.of(2026, 11, 13));
        assertThat(rows.get(0).getUnitPrice()).isEqualByComparingTo("1.1158");
    }

    /**
     * 更正批次同样不能丢交易号
     */
    @Test
    @DisplayName("改批次后交易号不丢")
    void correctBatchKeepsTradeNo() {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setShares(new BigDecimal("200.00"));
        buy.setCostPrice(new BigDecimal("1.1000"));
        buy.setOpenDate(LocalDate.of(2026, 10, 20));
        buy.setTradeNo(TRADE_NO);
        holdingService.buy(buy);

        var summary = holdingService.overview().getItems().stream()
                .filter(item -> KEY.equals(item.getVarietyKey()))
                .findFirst().orElseThrow();
        var batchId = summary.getBatches().get(0).getId();

        var batch = new com.lilac.domain.dto.holding.HoldingBatchUpdateRequest();
        batch.setId(Long.valueOf(String.valueOf(batchId)));
        batch.setShares(new BigDecimal("236.17"));
        batch.setCostPrice(new BigDecimal("1.1135"));
        batch.setOpenDate(LocalDate.of(2026, 11, 16));
        holdingService.updateBatch(batch);

        List<HoldingChange> rows = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY));
        // 更正会追加一条说明行，但原始买入那条的交易号必须留着
        assertThat(rows.stream().map(HoldingChange::getTradeNo))
                .contains(TRADE_NO);
        assertThat(holdingService.summaryOf(KEY).getTotalShares()).isEqualByComparingTo("236.17");
    }
}
