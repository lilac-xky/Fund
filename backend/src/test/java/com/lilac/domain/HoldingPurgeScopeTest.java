package com.lilac.domain;

import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingImportRequest;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.VarietyType;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.HoldingImportService;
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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 以账单为准的范围回归：只清与账单重叠的手工笔，账单里没有的补录必须留着
 */
@SpringBootTest
@Transactional
class HoldingPurgeScopeTest {

    /**
     * 测试品种主键
     */
    private static final String KEY = "OF:999981";

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private HoldingImportService holdingImportService;

    @Autowired
    private VarietyMapper varietyMapper;

    @Autowired
    private HoldingChangeMapper holdingChangeMapper;

    @Autowired
    private com.lilac.service.support.HoldingImportManualPurger manualPurger;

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
        variety.setVarietyCode("999981");
        variety.setVarietyName("清除范围测试基金C");
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }

    /**
     * 手工补录的转换转入在账单里没有对应行，勾「以账单为准」也不能删
     */
    @Test
    @DisplayName("账单里没有的手工补录必须保留")
    void keepsManualRowsWithoutBillCounterpart() {
        // 手工补录一笔转换转入 292.76 元（账单里没有）
        HoldingBuyRequest conversion = new HoldingBuyRequest();
        conversion.setVarietyKey(KEY);
        conversion.setShares(new BigDecimal("241.89"));
        conversion.setCostPrice(new BigDecimal("1.2103"));
        conversion.setOpenDate(LocalDate.of(2026, 8, 6));
        conversion.setNote("基金转换转入：由 OF:007467 转出 186.8 份");
        holdingService.buy(conversion);

        // 手工录了一笔 20 元的聚合买入，账单里也有 20 元
        HoldingBuyRequest aggregate = new HoldingBuyRequest();
        aggregate.setVarietyKey(KEY);
        aggregate.setShares(new BigDecimal("14.75"));
        aggregate.setCostPrice(new BigDecimal("1.3556"));
        aggregate.setOpenDate(LocalDate.of(2026, 7, 24));
        holdingService.buy(aggregate);

        HoldingImportRow bill = new HoldingImportRow();
        bill.setVarietyKey(KEY);
        bill.setAction("BUY");
        bill.setShares(new BigDecimal("14.75"));
        bill.setUnitPrice(new BigDecimal("1.3556"));
        bill.setTradeDate(LocalDate.of(2026, 7, 24));
        bill.setTradeNo("20260724001080012204880065969324");

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(bill));
        request.setReplaceManual(Boolean.TRUE);
        Long aggregateId = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                        .eq(HoldingChange::getVarietyKey, KEY)
                        .eq(HoldingChange::getChangeType, HoldingChangeType.BUY))
                .stream().filter(row -> row.getNote() == null).map(HoldingChange::getId)
                .findFirst().orElseThrow();
        request.setReplaceChangeIds(List.of(aggregateId));
        request.setReplaceChangeRevisions(Map.of(aggregateId.toString(),
                manualPurger.revisionOf(holdingChangeMapper.selectOneById(aggregateId))));
        holdingImportService.importBatch(request);

        List<HoldingChange> rows = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)
                .eq(HoldingChange::getChangeType, HoldingChangeType.BUY));
        // 转换转入 + 导入的 20 元，共 2 条；手工那笔 20 元被替换掉
        assertThat(rows).hasSize(2);
        assertThat(rows.stream().anyMatch(row -> row.getNote() != null
                && row.getNote().contains("基金转换转入"))).isTrue();
        assertThat(rows.stream().anyMatch(row -> "20260724001080012204880065969324"
                .equals(row.getTradeNo()))).isTrue();
        // 241.89 + 14.75 = 256.64
        assertThat(totalShares()).isEqualByComparingTo("256.64");
    }

    /**
     * 金额不同的独立手工笔保留，账单按自身金额入账
     */
    @Test
    @DisplayName("金额不同的手工笔与账单分别入账")
    void keepsManualRowsWithDifferentAmount() {
        HoldingBuyRequest other = new HoldingBuyRequest();
        other.setVarietyKey(KEY);
        other.setShares(new BigDecimal("10.00"));
        other.setCostPrice(new BigDecimal("3.0000"));
        other.setOpenDate(LocalDate.of(2026, 6, 1));
        holdingService.buy(other);

        HoldingImportRow bill = new HoldingImportRow();
        bill.setVarietyKey(KEY);
        bill.setAction("BUY");
        bill.setShares(new BigDecimal("14.75"));
        bill.setUnitPrice(new BigDecimal("1.3556"));
        bill.setTradeDate(LocalDate.of(2026, 7, 24));
        bill.setTradeNo("20260724001080012204880065969324");

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(bill));
        request.setReplaceManual(Boolean.TRUE);
        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(1);
        assertThat(totalShares()).isEqualByComparingTo("24.75");
        assertThat(holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY))).hasSize(2);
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
