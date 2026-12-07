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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 手工录入与账单导入重叠的回归：手工笔没有交易号，必须能按「以账单为准」替换掉
 */
@SpringBootTest
@Transactional
class HoldingManualImportOverlapTest {

    /**
     * 测试品种主键
     */
    private static final String KEY = "OF:999951";

    /**
     * 与账单一致的两笔交易号
     */
    private static final String NO_A = "20260724001080012204880065969324";

    private static final String NO_B = "20260902001080012204880070038854";

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private HoldingImportService holdingImportService;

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
        variety.setVarietyCode("999951");
        variety.setVarietyName("手工导入重叠测试基金C");
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }

    /**
     * 手工录了 30 元聚合笔，导入账单里 20 + 10 两笔明细：不替换会翻倍
     */
    @Test
    @DisplayName("不勾以账单为准时手工笔与导入笔叠加")
    void manualAndImportedAddUp() {
        manualBuy("22.09", "1.3581", LocalDate.of(2026, 10, 29));

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(NO_A, "14.75", "1.3556", LocalDate.of(2026, 7, 24)),
                buyRow(NO_B, "7.34", "1.3620", LocalDate.of(2026, 9, 2))));
        request.setReplaceManual(Boolean.FALSE);
        holdingImportService.importBatch(request);

        // 22.09 + 14.75 + 7.34 = 44.18，正是使用者看到「30 变 60」的成因
        assertThat(totalShares()).isEqualByComparingTo("44.18");
    }

    /**
     * 勾选以账单为准时，手工那笔被清掉，只剩账单的两笔明细
     */
    @Test
    @DisplayName("以账单为准时手工笔被替换")
    void replaceManualPurgesAggregate() {
        manualBuy("22.09", "1.3581", LocalDate.of(2026, 10, 29));

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(NO_A, "14.75", "1.3556", LocalDate.of(2026, 7, 24)),
                buyRow(NO_B, "7.34", "1.3620", LocalDate.of(2026, 9, 2))));
        request.setReplaceManual(Boolean.TRUE);
        holdingImportService.importBatch(request);

        // 只剩 14.75 + 7.34 = 22.09，金额回到 30 元
        assertThat(totalShares()).isEqualByComparingTo("22.09");
        List<HoldingChange> rows = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)
                .eq(HoldingChange::getChangeType, HoldingChangeType.BUY));
        assertThat(rows).hasSize(2);
        assertThat(rows.stream().map(HoldingChange::getTradeNo)).contains(NO_A, NO_B);
    }

    /**
     * 以账单为准只清手工流水，不动带交易号的导入记录
     */
    @Test
    @DisplayName("以账单为准不清除已导入的记录")
    void replaceManualKeepsImportedRows() {
        HoldingImportRequest first = new HoldingImportRequest();
        first.setRows(List.of(buyRow(NO_A, "14.75", "1.3556", LocalDate.of(2026, 7, 24))));
        holdingImportService.importBatch(first);

        // 再补一笔手工
        manualBuy("7.34", "1.3620", LocalDate.of(2026, 9, 2));

        HoldingImportRequest second = new HoldingImportRequest();
        second.setRows(List.of(buyRow(NO_B, "7.34", "1.3620", LocalDate.of(2026, 9, 2))));
        second.setReplaceManual(Boolean.TRUE);
        holdingImportService.importBatch(second);

        // 手工那笔被清，导入的两笔都在
        List<HoldingChange> rows = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)
                .eq(HoldingChange::getChangeType, HoldingChangeType.BUY));
        assertThat(rows).hasSize(2);
        assertThat(rows.stream().map(HoldingChange::getTradeNo)).contains(NO_A, NO_B);
        assertThat(totalShares()).isEqualByComparingTo("22.09");
    }

    /**
     * 录一笔手工买入
     *
     * @param shares 份额
     * @param cost   成本价
     * @param date   建仓日
     */
    private void manualBuy(String shares, String cost, LocalDate date) {
        HoldingBuyRequest request = new HoldingBuyRequest();
        request.setVarietyKey(KEY);
        request.setShares(new BigDecimal(shares));
        request.setCostPrice(new BigDecimal(cost));
        request.setOpenDate(date);
        holdingService.buy(request);
    }

    /**
     * 造一条导入行
     *
     * @param tradeNo 交易号
     * @param shares  份额
     * @param cost    净值
     * @param date    成交日
     * @return 导入行
     */
    private HoldingImportRow buyRow(String tradeNo, String shares, String cost, LocalDate date) {
        HoldingImportRow row = new HoldingImportRow();
        row.setVarietyKey(KEY);
        row.setAction("BUY");
        row.setShares(new BigDecimal(shares));
        row.setUnitPrice(new BigDecimal(cost));
        row.setTradeDate(date);
        row.setTradeNo(tradeNo);
        return row;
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
