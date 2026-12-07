package com.lilac.domain;

import com.lilac.domain.dto.holding.HoldingImportRequest;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.vo.HoldingImportResultVO;
import com.lilac.enums.VarietyType;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 补录历史卖出的回归：早前卖出后能补更早的卖出，且不同基金互不连坐
 */
@SpringBootTest
@Transactional
class HoldingLedgerReplayTest {

    /**
     * 先卖后补的品种，验证补录早前卖出不被后续卖出挡住
     */
    private static final String FILL_KEY = "OF:999911";

    /**
     * 数据不全的品种，验证只跳过它自己
     */
    private static final String BROKEN_KEY = "OF:999912";

    /**
     * 正常品种，验证与不合的基金同批时照常写入
     */
    private static final String OK_KEY = "OF:999913";

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private HoldingImportService holdingImportService;

    @Autowired
    private VarietyMapper varietyMapper;

    /**
     * 准备三个测试品种
     */
    @BeforeEach
    void setUp() {
        ensure(FILL_KEY, "999911", "补录顺序测试基金C");
        ensure(BROKEN_KEY, "999912", "数据不全测试基金C");
        ensure(OK_KEY, "999913", "同批正常测试基金C");
    }

    /**
     * 先买入、再卖出一部分、最后补录一笔更早的卖出，三笔都要生效且份额按日期算
     */
    @Test
    @DisplayName("补录早于已有卖出的卖出不会被挡住")
    void backdatedSellBeforeExistingSell() {
        holdingService.buy(buyRequest(FILL_KEY, "500.00", "1.5000", LocalDate.of(2026, 6, 1)));

        HoldingSellRequest later = new HoldingSellRequest();
        later.setVarietyKey(FILL_KEY);
        later.setShares(new BigDecimal("186.80"));
        later.setTradeDate(LocalDate.of(2026, 8, 7));
        holdingService.sell(later);
        assertThat(totalShares(FILL_KEY)).isEqualByComparingTo("313.20");

        // 补录一笔更早的卖出，不应被已有的 8-07 卖出抢光批次
        HoldingSellRequest earlier = new HoldingSellRequest();
        earlier.setVarietyKey(FILL_KEY);
        earlier.setShares(new BigDecimal("100.00"));
        earlier.setTradeDate(LocalDate.of(2026, 7, 1));
        holdingService.sell(earlier);

        assertThat(totalShares(FILL_KEY)).isEqualByComparingTo("213.20");
    }

    /**
     * 补录早前的卖出后，后面那笔卖出的留痕份额也要重算，账本前后一致
     */
    @Test
    @DisplayName("回放后留痕的份额前后值自洽")
    void replayKeepsChangeLedgerConsistent() {
        holdingService.buy(buyRequest(FILL_KEY, "500.00", "1.5000", LocalDate.of(2026, 6, 1)));

        HoldingSellRequest later = new HoldingSellRequest();
        later.setVarietyKey(FILL_KEY);
        later.setShares(new BigDecimal("200.00"));
        later.setTradeDate(LocalDate.of(2026, 8, 7));
        holdingService.sell(later);

        HoldingSellRequest earlier = new HoldingSellRequest();
        earlier.setVarietyKey(FILL_KEY);
        earlier.setShares(new BigDecimal("100.00"));
        earlier.setTradeDate(LocalDate.of(2026, 7, 1));
        holdingService.sell(earlier);

        var query = new com.lilac.domain.dto.holding.HoldingChangeQueryRequest();
        query.setVarietyKey(FILL_KEY);
        var rows = holdingService.listChanges(query);
        var sells = rows.stream()
                .filter(row -> com.lilac.enums.HoldingChangeType.SELL == row.getChangeType())
                .toList();
        assertThat(sells).hasSize(2);
        // 按日期升序回放：7-01 那次之后剩 400，8-07 那次之后剩 200
        var oneMonth = sells.stream().filter(row -> LocalDate.of(2026, 7, 1).equals(row.getOpenDate()))
                .findFirst().orElseThrow();
        var twoMonth = sells.stream().filter(row -> LocalDate.of(2026, 8, 7).equals(row.getOpenDate()))
                .findFirst().orElseThrow();
        assertThat(oneMonth.getAfterShares()).isEqualByComparingTo("400.00");
        assertThat(twoMonth.getAfterShares()).isEqualByComparingTo("200.00");
    }

    /**
     * 一批里有一只基金数据不全时，只跳过它自己，其余基金照常写入
     */
    @Test
    @DisplayName("一只基金数据不合不连坐其他基金")
    void brokenFundDoesNotBlockOthers() {
        HoldingImportRow ok = new HoldingImportRow();
        ok.setSeq(1);
        ok.setVarietyKey(OK_KEY);
        ok.setAction("BUY");
        ok.setShares(new BigDecimal("10.00"));
        ok.setUnitPrice(new BigDecimal("1.5000"));
        ok.setTradeDate(LocalDate.of(2026, 5, 6));

        // 该品种没有任何买入，卖出必然份额不足
        HoldingImportRow broken = new HoldingImportRow();
        broken.setSeq(2);
        broken.setVarietyKey(BROKEN_KEY);
        broken.setAction("SELL");
        broken.setShares(new BigDecimal("8.00"));
        broken.setUnitPrice(new BigDecimal("1.5000"));
        broken.setTradeDate(LocalDate.of(2026, 5, 7));

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(ok, broken));
        HoldingImportResultVO vo = holdingImportService.importBatch(request);

        assertThat(vo.getImportedCount()).isEqualTo(1);
        assertThat(vo.getSkippedCount()).isEqualTo(1);
        assertThat(totalShares(OK_KEY)).isEqualByComparingTo("10.00");
        assertThat(totalShares(BROKEN_KEY)).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(vo.getNote()).contains("跳过");
    }

    /**
     * 补录的买入早于已有卖出时，卖出该扣哪一批会变，账本要重放
     */
    @Test
    @DisplayName("补录更早的买入后后续卖出按新批次扣减")
    void backdatedBuyRepointsLaterSell() {
        holdingService.buy(buyRequest(FILL_KEY, "100.00", "2.0000", LocalDate.of(2026, 8, 1)));

        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(FILL_KEY);
        sell.setShares(new BigDecimal("100.00"));
        sell.setTradeDate(LocalDate.of(2026, 8, 10));
        holdingService.sell(sell);
        assertThat(totalShares(FILL_KEY)).isEqualByComparingTo(BigDecimal.ZERO);

        // 补一笔更早的买入：8-10 那笔卖出应改扣这一批，后面那批完整保留
        holdingService.buy(buyRequest(FILL_KEY, "80.00", "1.0000", LocalDate.of(2026, 7, 1)));
        assertThat(totalShares(FILL_KEY)).isEqualByComparingTo("80.00");
    }

    /**
     * 建请求的便捷封装
     *
     * @param varietyKey 品种主键
     * @param shares     份额
     * @param cost       成本价
     * @param date       建仓日
     * @return 买入请求
     */
    private com.lilac.domain.dto.holding.HoldingBuyRequest buyRequest(String varietyKey, String shares,
                                                                     String cost, LocalDate date) {
        com.lilac.domain.dto.holding.HoldingBuyRequest request =
                new com.lilac.domain.dto.holding.HoldingBuyRequest();
        request.setVarietyKey(varietyKey);
        request.setShares(new BigDecimal(shares));
        request.setCostPrice(new BigDecimal(cost));
        request.setOpenDate(date);
        return request;
    }

    /**
     * 取持有中份额合计
     *
     * @param varietyKey 品种主键
     * @return 份额
     */
    private BigDecimal totalShares(String varietyKey) {
        BigDecimal total = holdingService.summaryOf(varietyKey).getTotalShares();
        return total == null ? BigDecimal.ZERO : total;
    }

    /**
     * 保证测试品种存在
     *
     * @param key  业务主键
     * @param code 代码
     * @param name 名称
     */
    private void ensure(String key, String code, String name) {
        if (varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, key)) != null) {
            return;
        }
        Variety variety = new Variety();
        variety.setVarietyKey(key);
        variety.setVarietyCode(code);
        variety.setVarietyName(name);
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }
}
