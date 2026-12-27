package com.lilac.domain;

import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingImportMatch;
import com.lilac.domain.dto.holding.HoldingImportRequest;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.entity.FundNetWorth;
import com.lilac.domain.entity.Holding;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.ledger.HoldingLedgerReplayer;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.VarietyType;
import com.lilac.mapper.FundNetWorthMapper;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.HoldingMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.HoldingImportService;
import com.lilac.service.HoldingService;
import com.lilac.service.support.HoldingImportManualPurger;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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

    @Autowired
    private HoldingImportManualPurger manualPurger;

    @Autowired
    private HoldingMapper holdingMapper;

    @Autowired
    private FundNetWorthMapper fundNetWorthMapper;

    @Autowired
    private HoldingLedgerReplayer ledgerReplayer;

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
        confirmReplacement(request, manualChangeId());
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
        confirmReplacement(second, manualChangeId());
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
     * 旧请求只有替换意图没有明确流水主键，整组拒绝且不删除手工、不导入账单
     */
    @Test
    @DisplayName("无明确确认的替换不删除手工流水")
    void replaceManualWithoutConfirmationKeepsRows() {
        manualBuy("22.09", "1.3581", LocalDate.of(2026, 10, 29));
        Long manualId = manualChangeId();
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(NO_A, "14.75", "1.3556", LocalDate.of(2026, 7, 24)),
                buyRow(NO_B, "7.34", "1.3620", LocalDate.of(2026, 9, 2))));
        request.setReplaceManual(Boolean.TRUE);

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows()).allMatch(row -> Boolean.FALSE.equals(row.getSuccess()));
        assertThat(result.getRows().get(0).getMessage()).contains("手工流水");
        assertThat(totalShares()).isEqualByComparingTo("22.09");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
    }

    /**
     * 跨月独立手工买入不能因金额大小被旧替换意图删除
     */
    @Test
    @DisplayName("跨月独立手工交易不被无确认导入替换")
    void crossMonthIndependentManualTradesSurvive() {
        manualBuy("1000", "1.0000", LocalDate.of(2026, 3, 1));
        Long originalId = manualChangeId();
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(NO_A, "2000", "1.0000", LocalDate.of(2026, 10, 1))));
        request.setReplaceManual(Boolean.TRUE);

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(1);
        assertThat(totalShares()).isEqualByComparingTo("3000");
        assertThat(holdingChangeMapper.selectOneById(originalId)).isNotNull();
    }

    /**
     * 手工卖出与账单买入同日同额时仍不允许替换
     */
    @Test
    void buyCannotReplaceManualSell() {
        LocalDate date = LocalDate.of(2026, 10, 1);
        manualBuy("1000", "1", date.minusDays(1));
        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("300"));
        sell.setTradeDate(date);
        holdingService.sell(sell);
        Long sellId = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getChangeType, HoldingChangeType.SELL)).getId();
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(NO_A, "300", "1", date)));
        request.setReplaceManual(Boolean.TRUE);
        confirmReplacement(request, sellId);

        assertThat(holdingImportService.importBatch(request).getImportedCount()).isZero();
        assertThat(holdingChangeMapper.selectOneById(sellId)).isNotNull();
        assertThat(totalShares()).isEqualByComparingTo("700");
    }

    /**
     * 拒绝用已过期预览替换同一主键的流水
     */
    @Test
    void changedManualRevisionBlocksReplacement() {
        LocalDate date = LocalDate.of(2026, 10, 1);
        manualBuy("200", "1", date);
        Long id = manualChangeId();
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(NO_A, "200", "1", date)));
        request.setReplaceManual(Boolean.TRUE);
        confirmReplacement(request, id);
        HoldingChange changed = holdingChangeMapper.selectOneById(id);
        changed.setNote("核对后修改备注");
        holdingChangeMapper.update(changed);

        assertThat(holdingImportService.importBatch(request).getRows().getFirst().getMessage()).contains("预览版本");
        assertThat(holdingChangeMapper.selectOneById(id)).isNotNull();
        assertThat(totalShares()).isEqualByComparingTo("200");
    }

    /**
     * 各品种只处理本组的替换流水，未重叠的第三组同时入账
     */
    @Test
    void replacementSelectionsStayWithinEachFundGroup() {
        LocalDate date = LocalDate.of(2026, 10, 1);
        manualBuy("200", "1", date);
        Long firstId = manualChangeId();
        String otherKey = addVarietyAndBuy("999952", date);
        String independentKey = addVarietyAndBuy("999953", date);
        HoldingChange secondManual = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, otherKey));
        HoldingImportRow second = buyRow(NO_B, "200", "1", date);
        second.setVarietyKey(otherKey);
        HoldingImportRow third = buyRow("ORDER-THIRD", "100", "1", date.plusDays(3));
        third.setVarietyKey(independentKey);
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(NO_A, "200", "1", date), second, third));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(firstId, secondManual.getId()));
        request.setReplaceChangeRevisions(Map.of(firstId.toString(),
                manualPurger.revisionOf(holdingChangeMapper.selectOneById(firstId)),
                secondManual.getId().toString(), manualPurger.revisionOf(secondManual)));

        assertThat(holdingImportService.importBatch(request).getImportedCount()).isEqualTo(3);
        assertThat(holdingChangeMapper.selectOneById(firstId)).isNull();
        assertThat(holdingChangeMapper.selectOneById(secondManual.getId())).isNull();
        assertThat(holdingImportService.importBatch(requestForRetry(request)).getImportedCount()).isZero();
    }

    /**
     * 同日同额两笔账单对应一条手工流水：没有明确选择时整组零写入并给出歧义原因
     */
    @Test
    @DisplayName("同日同额账单歧义在提交时整组拒绝")
    void ambiguousSameDayBillsRejectWithoutChoice() {
        manualBuy("100", "1", LocalDate.of(2026, 3, 1));
        Long manualId = manualChangeId();
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(
                buyRow(1, "AMB-A", "100", "1", LocalDate.of(2026, 3, 1)),
                buyRow(2, "AMB-B", "100", "1", LocalDate.of(2026, 3, 1))));
        request.setReplaceManual(Boolean.TRUE);

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows()).allMatch(row -> Boolean.FALSE.equals(row.getSuccess()));
        assertThat(result.getRows().get(0).getMessage()).contains("同日同额").contains("选择");
        assertThat(totalShares()).isEqualByComparingTo("100");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(tradeNosOf(KEY)).isEmpty();
    }

    /**
     * 两笔同日同额账单中明确绑定第一笔：第一笔替换手工，第二笔作为独立交易导入
     */
    @Test
    @DisplayName("歧义中明确选择一笔替换，另一笔作为独立交易导入")
    void ambiguousSameDayBillsExplicitChoice() {
        manualBuy("100", "1", LocalDate.of(2026, 3, 1));
        Long manualId = manualChangeId();
        HoldingChange manual = holdingChangeMapper.selectOneById(manualId);
        Long originalHoldingId = manual.getHoldingId();
        HoldingImportRow first = buyRow(1, "AMB-A", "100", "1", LocalDate.of(2026, 3, 1));
        HoldingImportRow second = buyRow(2, "AMB-B", "100", "1", LocalDate.of(2026, 3, 1));
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(first, second));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeMatches(List.of(match(manualId, List.of("AMB-A"))));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(2);
        assertThat(result.getSkippedCount()).isZero();
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNull();
        assertThat(totalShares()).isEqualByComparingTo("200");
        assertThat(tradeNosOf(KEY)).containsExactlyInAnyOrder("AMB-A", "AMB-B");
        HoldingChange billA = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getTradeNo, "AMB-A"));
        assertThat(billA.getHoldingId()).isEqualTo(originalHoldingId);
        assertThat(holdingMapper.selectOneById(originalHoldingId)).isNotNull();
        assertThat(holdingMapper.selectOneById(originalHoldingId).getShares()).isEqualByComparingTo("100");
        var receiptA = result.getRows().stream().filter(row -> Integer.valueOf(1).equals(row.getSeq()))
                .findFirst().orElseThrow();
        assertThat(receiptA.getChangeId()).isEqualTo(billA.getId().toString());
        assertThat(receiptA.getHoldingId()).isEqualTo(String.valueOf(originalHoldingId));
        assertThat(receiptA.getReplacedChangeIds()).containsExactly(String.valueOf(manualId));
        var receiptB = result.getRows().stream().filter(row -> Integer.valueOf(2).equals(row.getSeq()))
                .findFirst().orElseThrow();
        assertThat(receiptB.getReplacedChangeIds()).isEmpty();
        assertThat(receiptB.getHoldingId()).isNotEqualTo(String.valueOf(originalHoldingId));
    }

    /**
     * 两笔同日同额账单只勾选其中一笔时，只导入被勾选的那一笔
     */
    @Test
    @DisplayName("只勾选一笔候选时只导入该笔并沿用原批次")
    void explicitChoiceImportsOnlySelectedBill() {
        manualBuy("100", "1", LocalDate.of(2026, 3, 1));
        Long manualId = manualChangeId();
        Long originalHoldingId = holdingChangeMapper.selectOneById(manualId).getHoldingId();
        HoldingImportRow first = buyRow(1, "ONLY-A", "100", "1", LocalDate.of(2026, 3, 1));
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(first));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeMatches(List.of(match(manualId, List.of("ONLY-A"))));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(1);
        assertThat(totalShares()).isEqualByComparingTo("100");
        assertThat(tradeNosOf(KEY)).containsExactly("ONLY-A");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNull();
        HoldingChange bill = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getTradeNo, "ONLY-A"));
        assertThat(bill.getHoldingId()).isEqualTo(originalHoldingId);
    }

    /**
     * 一条账单同时候选两条手工流水：未明确归属时拒绝，明确归一条后可替换
     */
    @Test
    @DisplayName("一条账单同时候选两条手工流水时需明确归属")
    void oneBillSharedByTwoManualChangesNeedsOwner() {
        LocalDate date = LocalDate.of(2026, 3, 2);
        manualBuy("100", "1", date);
        manualBuy("100", "1", date);
        List<Long> ids = manualBuyIds();
        HoldingImportRow bill = buyRow(1, "SHARED-1", "100", "1", date);
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(bill));
        request.setReplaceManual(Boolean.TRUE);

        var rejected = holdingImportService.importBatch(request);
        assertThat(rejected.getImportedCount()).isZero();
        assertThat(rejected.getRows().get(0).getMessage()).contains("多条手工流水");
        assertThat(totalShares()).isEqualByComparingTo("200");
        assertThat(tradeNosOf(KEY)).isEmpty();

        HoldingImportRequest confirmed = new HoldingImportRequest();
        confirmed.setRows(List.of(bill));
        confirmed.setReplaceManual(Boolean.TRUE);
        confirmed.setReplaceChangeMatches(List.of(match(ids.get(0), List.of("SHARED-1"))));
        var result = holdingImportService.importBatch(confirmed);

        assertThat(result.getImportedCount()).isEqualTo(1);
        assertThat(holdingChangeMapper.selectOneById(ids.get(0))).isNull();
        assertThat(holdingChangeMapper.selectOneById(ids.get(1))).isNotNull();
        assertThat(totalShares()).isEqualByComparingTo("200");
        assertThat(tradeNosOf(KEY)).containsExactly("SHARED-1");
    }

    /**
     * 两条手工流水都认领同一笔账单时按重复认领拒绝
     */
    @Test
    @DisplayName("两笔手工流水不能复用同一交易号")
    void duplicateClaimRejected() {
        LocalDate date = LocalDate.of(2026, 3, 3);
        manualBuy("100", "1", date);
        manualBuy("100", "1", date);
        List<Long> ids = manualBuyIds();
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(1, "DUP-1", "100", "1", date)));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeMatches(List.of(
                match(ids.get(0), List.of("DUP-1")),
                match(ids.get(1), List.of("DUP-1"))));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows().get(0).getMessage()).contains("不能用来替换多条手工流水");
        assertThat(holdingChangeMapper.selectOneById(ids.get(0))).isNotNull();
        assertThat(holdingChangeMapper.selectOneById(ids.get(1))).isNotNull();
        assertThat(totalShares()).isEqualByComparingTo("200");
        assertThat(tradeNosOf(KEY)).isEmpty();
    }

    /**
     * 多组汇总候选共享账单行时标为歧义，显式选完整一组后可替换
     */
    @Test
    @DisplayName("多组汇总候选共享账单行时需明确选择完整一组")
    void aggregateCandidatesSharingRowsAreAmbiguous() {
        manualBuy("30", "1", LocalDate.of(2026, 3, 10));
        Long manualId = manualChangeId();
        HoldingImportRow a = buyRow(1, "AGG-A", "10", "1", LocalDate.of(2026, 4, 1));
        HoldingImportRow b = buyRow(2, "AGG-B", "20", "1", LocalDate.of(2026, 4, 2));
        HoldingImportRow c = buyRow(3, "AGG-C", "10", "1", LocalDate.of(2026, 4, 3));
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(a, b, c));
        request.setReplaceManual(Boolean.TRUE);

        var rejected = holdingImportService.importBatch(request);
        assertThat(rejected.getImportedCount()).isZero();
        assertThat(rejected.getRows().get(0).getMessage()).contains("完整的一组");
        assertThat(totalShares()).isEqualByComparingTo("30");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(tradeNosOf(KEY)).isEmpty();

        HoldingImportRequest confirmed = new HoldingImportRequest();
        confirmed.setRows(List.of(a, b, c));
        confirmed.setReplaceManual(Boolean.TRUE);
        confirmed.setReplaceChangeMatches(List.of(match(manualId, List.of("AGG-A", "AGG-B"))));
        var result = holdingImportService.importBatch(confirmed);

        assertThat(result.getImportedCount()).isEqualTo(3);
        assertThat(totalShares()).isEqualByComparingTo("40");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNull();
        assertThat(tradeNosOf(KEY)).containsExactlyInAnyOrder("AGG-A", "AGG-B", "AGG-C");
    }

    /**
     * 汇总匹配必须提交完整的一组，只选其中一笔按不匹配拒绝
     */
    @Test
    @DisplayName("汇总映射只提交一笔明细时拒绝")
    void aggregateMappingMustCoverWholeGroup() {
        manualBuy("30", "1", LocalDate.of(2026, 3, 11));
        Long manualId = manualChangeId();
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(
                buyRow(1, "AGG2-A", "10", "1", LocalDate.of(2026, 4, 10)),
                buyRow(2, "AGG2-B", "20", "1", LocalDate.of(2026, 4, 11))));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeMatches(List.of(match(manualId, List.of("AGG2-A"))));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows().get(0).getMessage()).contains("不符");
        assertThat(totalShares()).isEqualByComparingTo("30");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(tradeNosOf(KEY)).isEmpty();
    }

    /**
     * 显式映射缺少原流水版本时拒绝该组
     */
    @Test
    @DisplayName("显式映射缺少原流水版本时拒绝")
    void explicitMappingRequiresRevision() {
        LocalDate date = LocalDate.of(2026, 3, 12);
        manualBuy("100", "1", date);
        Long manualId = manualChangeId();
        HoldingImportMatch match = match(manualId, List.of("REV-1"));
        match.setRevision(" ");
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(1, "REV-1", "100", "1", date)));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeMatches(List.of(match));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows().get(0).getMessage()).contains("预览版本");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(totalShares()).isEqualByComparingTo("100");
        assertThat(tradeNosOf(KEY)).isEmpty();
    }

    /**
     * 显式映射认领的账单不在本次勾选范围内时拒绝
     */
    @Test
    @DisplayName("显式映射的账单在本次范围外时拒绝")
    void explicitMappingOutsideSelectedRowsRejected() {
        LocalDate date = LocalDate.of(2026, 3, 13);
        manualBuy("100", "1", date);
        Long manualId = manualChangeId();
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(1, "OUT-B", "100", "1", date)));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeMatches(List.of(match(manualId, List.of("OUT-A"))));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows().get(0).getMessage()).contains("不在本次导入范围");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(totalShares()).isEqualByComparingTo("100");
        assertThat(tradeNosOf(KEY)).isEmpty();
    }

    /**
     * 旧字段只能确认唯一匹配：与显式歧义选择同时传入时按不一致拒绝
     */
    @Test
    @DisplayName("两套替换字段不一致时拒绝")
    void legacyAndExplicitSelectionsMustAgree() {
        LocalDate date = LocalDate.of(2026, 3, 14);
        manualBuy("100", "1", date);
        Long manualId = manualChangeId();
        HoldingChange manual = holdingChangeMapper.selectOneById(manualId);
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(
                buyRow(1, "BOTH-A", "100", "1", date),
                buyRow(2, "BOTH-B", "100", "1", date)));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(manualId));
        request.setReplaceChangeRevisions(Map.of(manualId.toString(), manualPurger.revisionOf(manual)));
        request.setReplaceChangeMatches(List.of(match(manualId, List.of("BOTH-A"))));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows().get(0).getMessage()).contains("不一致");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(totalShares()).isEqualByComparingTo("100");
        assertThat(tradeNosOf(KEY)).isEmpty();
    }

    /**
     * 旧字段与新字段指向同一唯一匹配时正常通过
     */
    @Test
    @DisplayName("两套替换字段一致时通过")
    void legacyAndExplicitSelectionsAgree() {
        LocalDate date = LocalDate.of(2026, 3, 15);
        manualBuy("100", "1", date);
        Long manualId = manualChangeId();
        HoldingChange manual = holdingChangeMapper.selectOneById(manualId);
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(1, "AGREE-1", "100", "1", date)));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(manualId));
        request.setReplaceChangeRevisions(Map.of(manualId.toString(), manualPurger.revisionOf(manual)));
        request.setReplaceChangeMatches(List.of(match(manualId, List.of("AGREE-1"))));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(1);
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNull();
        assertThat(totalShares()).isEqualByComparingTo("100");
        assertThat(tradeNosOf(KEY)).containsExactly("AGREE-1");
    }

    /**
     * 歧义基金组被拒绝不影响同请求内的独立基金
     */
    @Test
    @DisplayName("歧义拒绝只影响相关基金组")
    void ambiguousGroupDoesNotBlockIndependentFund() {
        LocalDate date = LocalDate.of(2026, 3, 16);
        manualBuy("100", "1", date);
        Long manualId = manualChangeId();
        String otherKey = addVarietyAndBuy("999956", date);
        HoldingImportRow otherBill = new HoldingImportRow();
        otherBill.setSeq(3);
        otherBill.setVarietyKey(otherKey);
        otherBill.setAction("BUY");
        otherBill.setShares(new BigDecimal("50"));
        otherBill.setUnitPrice(BigDecimal.ONE);
        otherBill.setTradeDate(LocalDate.of(2026, 3, 20));
        otherBill.setTradeNo("IDP-OTHER");
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(
                buyRow(1, "IDP-A", "100", "1", date),
                buyRow(2, "IDP-B", "100", "1", date),
                otherBill));
        request.setReplaceManual(Boolean.TRUE);

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(1);
        assertThat(result.getSkippedCount()).isEqualTo(2);
        assertThat(result.getRows().get(0).getMessage()).contains("同日同额");
        assertThat(result.getRows().get(2).getSuccess()).isTrue();
        assertThat(totalShares()).isEqualByComparingTo("100");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(tradeNosOf(KEY)).isEmpty();
        assertThat(holdingService.summaryOf(otherKey).getTotalShares()).isEqualByComparingTo("250");
    }

    /**
     * 等价一对一替换在已有部分卖出时仍成功，原卖出与原批次保持不变
     */
    @Test
    @DisplayName("部分卖出后导入对应买入账单按最终流水回放")
    void equivalentReplacementKeepsBatchAfterPartialSell() {
        LocalDate buyDate = LocalDate.of(2026, 3, 1);
        LocalDate sellDate = LocalDate.of(2026, 4, 1);
        manualBuy("100", "1", buyDate);
        Long manualId = manualChangeId();
        Long originalHoldingId = holdingChangeMapper.selectOneById(manualId).getHoldingId();
        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("30"));
        sell.setTradeDate(sellDate);
        holdingService.sell(sell);
        HoldingChange originalSell = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getChangeType, HoldingChangeType.SELL));
        assertThat(originalSell.getHoldingId()).isNull();
        BigDecimal sellUnitPrice = originalSell.getUnitPrice();
        BigDecimal sellAfterShares = originalSell.getAfterShares();
        assertThat(totalShares()).isEqualByComparingTo("70");

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(1, "BILL-PARTIAL", "100", "1", buyDate)));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(manualId));
        request.setReplaceChangeRevisions(Map.of(manualId.toString(),
                manualPurger.revisionOf(holdingChangeMapper.selectOneById(manualId))));
        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(1);
        assertThat(totalShares()).isEqualByComparingTo("70");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNull();
        HoldingChange keptSell = holdingChangeMapper.selectOneById(originalSell.getId());
        assertThat(keptSell).isNotNull();
        assertThat(keptSell.getOpenDate()).isEqualTo(sellDate);
        assertThat(keptSell.getShares()).isEqualByComparingTo("30");
        assertThat(keptSell.getUnitPrice()).isEqualByComparingTo(sellUnitPrice);
        assertThat(keptSell.getAfterShares()).isEqualByComparingTo(sellAfterShares);
        assertThat(keptSell.getHoldingId()).isNull();
        HoldingChange bill = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getTradeNo, "BILL-PARTIAL"));
        assertThat(bill).isNotNull();
        assertThat(bill.getHoldingId()).isEqualTo(originalHoldingId);
        var historyQuery = new com.lilac.domain.dto.holding.HoldingChangeQueryRequest();
        historyQuery.setVarietyKey(KEY);
        var history = holdingService.listChanges(historyQuery);
        assertThat(history.stream().filter(row -> "BILL-PARTIAL".equals(row.getTradeNo())).count()).isEqualTo(1);
        Holding batch = holdingMapper.selectOneById(originalHoldingId);
        assertThat(batch).isNotNull();
        assertThat(batch.getShares()).isEqualByComparingTo("70");
        assertThat(batch.getOpenDate()).isEqualTo(buyDate);
        assertThat(batch.getCostPrice()).isEqualByComparingTo("1");
    }

    /**
     * 汇总替换里更晚的买入日无法覆盖历史卖出：整组拒绝且账本、批次、卖出不变
     */
    @Test
    @DisplayName("替换后买入日晚于已有卖出时整组拒绝")
    void replacementLaterThanExistingSellRejected() {
        manualBuy("30", "1", LocalDate.of(2026, 3, 1));
        Long manualId = manualChangeId();
        Long originalHoldingId = holdingChangeMapper.selectOneById(manualId).getHoldingId();
        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("25"));
        sell.setTradeDate(LocalDate.of(2026, 4, 1));
        holdingService.sell(sell);
        HoldingChange originalSell = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getChangeType, HoldingChangeType.SELL));
        BigDecimal sellUnitPrice = originalSell.getUnitPrice();
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(
                buyRow(1, "LATE-1", "20", "1", LocalDate.of(2026, 2, 1)),
                buyRow(2, "LATE-2", "10", "1", LocalDate.of(2026, 5, 1))));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(manualId));
        request.setReplaceChangeRevisions(Map.of(manualId.toString(),
                manualPurger.revisionOf(holdingChangeMapper.selectOneById(manualId))));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows().get(0).getMessage()).contains("日期或份额冲突");
        assertThat(totalShares()).isEqualByComparingTo("5");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(tradeNosOf(KEY)).isEmpty();
        HoldingChange keptSell = holdingChangeMapper.selectOneById(originalSell.getId());
        assertThat(keptSell.getOpenDate()).isEqualTo(LocalDate.of(2026, 4, 1));
        assertThat(keptSell.getShares()).isEqualByComparingTo("25");
        assertThat(keptSell.getUnitPrice()).isEqualByComparingTo(sellUnitPrice);
        Holding batch = holdingMapper.selectOneById(originalHoldingId);
        assertThat(batch.getShares()).isEqualByComparingTo("5");
    }

    /**
     * 金额按净值折算后份额不足以覆盖已有卖出：整组拒绝且原账本不变
     */
    @Test
    @DisplayName("金额折算后份额不足时整组拒绝")
    void convertedSharesInsufficientRejected() {
        ensureNav("999951", LocalDate.of(2026, 3, 1), "2");
        manualBuy("100", "1", LocalDate.of(2026, 3, 1));
        Long manualId = manualChangeId();
        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("80"));
        sell.setTradeDate(LocalDate.of(2026, 4, 1));
        holdingService.sell(sell);
        assertThat(totalShares()).isEqualByComparingTo("20");
        HoldingImportRow bill = new HoldingImportRow();
        bill.setSeq(1);
        bill.setVarietyKey(KEY);
        bill.setAction("BUY");
        bill.setAmount(new BigDecimal("100"));
        bill.setTradeDate(LocalDate.of(2026, 3, 1));
        bill.setTradeNo("AMT-1");
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(bill));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(manualId));
        request.setReplaceChangeRevisions(Map.of(manualId.toString(),
                manualPurger.revisionOf(holdingChangeMapper.selectOneById(manualId))));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows().get(0).getMessage()).contains("日期或份额冲突");
        assertThat(totalShares()).isEqualByComparingTo("20");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(tradeNosOf(KEY)).isEmpty();
    }

    /**
     * 同日同额候选存在时，显式提交异日同额账单不能绕过同日校验
     */
    @Test
    @DisplayName("显式选择异日同额账单被拒绝")
    void explicitDifferentDayBillRejected() {
        LocalDate date = LocalDate.of(2026, 3, 20);
        manualBuy("100", "1", date);
        Long manualId = manualChangeId();
        HoldingImportRow sameDay = buyRow(1, "DT-SAME", "100", "1", date);
        HoldingImportRow otherDay = buyRow(2, "DT-OTHER", "100", "1", date.plusDays(1));
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(sameDay, otherDay));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeMatches(List.of(match(manualId, List.of("DT-OTHER"))));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows().get(0).getMessage()).contains("不符").contains("重新预览");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(totalShares()).isEqualByComparingTo("100");
        assertThat(tradeNosOf(KEY)).isEmpty();

        // 同日候选存在时也不能用两笔汇总绕过
        HoldingImportRequest aggregate = new HoldingImportRequest();
        aggregate.setRows(List.of(sameDay, otherDay));
        aggregate.setReplaceManual(Boolean.TRUE);
        aggregate.setReplaceChangeMatches(List.of(match(manualId, List.of("DT-SAME", "DT-OTHER"))));
        var aggregateResult = holdingImportService.importBatch(aggregate);
        assertThat(aggregateResult.getImportedCount()).isZero();
        assertThat(aggregateResult.getRows().get(0).getMessage()).contains("不符");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(totalShares()).isEqualByComparingTo("100");
        assertThat(tradeNosOf(KEY)).isEmpty();
    }

    /**
     * 按金额汇总的账单按分取整后应与手工流水同额，唯一方案可整组替换
     */
    @Test
    @DisplayName("按金额汇总的账单按分匹配并可整组替换")
    void amountAggregateMatchesInCents() {
        manualBuy("22.09", "1.3581", LocalDate.of(2026, 10, 29));
        Long manualId = manualChangeId();
        ensureNav("999951", LocalDate.of(2026, 7, 24), "1.3581");
        ensureNav("999951", LocalDate.of(2026, 9, 2), "1.3581");
        HoldingImportRow first = amountRow(1, "AMT-AGG-A", "20", LocalDate.of(2026, 7, 24));
        HoldingImportRow second = amountRow(2, "AMT-AGG-B", "10", LocalDate.of(2026, 9, 2));

        var matches = manualPurger.matches(KEY, List.of(first, second));
        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).candidateSets()).hasSize(1);
        assertThat(matches.get(0).candidateSets().get(0).tradeNos())
                .containsExactlyInAnyOrder("AMT-AGG-A", "AMT-AGG-B");

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(first, second));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(manualId));
        request.setReplaceChangeRevisions(Map.of(manualId.toString(),
                manualPurger.revisionOf(holdingChangeMapper.selectOneById(manualId))));
        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(2);
        assertThat(totalShares()).isEqualByComparingTo("22.09");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNull();
        assertThat(tradeNosOf(KEY)).containsExactlyInAnyOrder("AMT-AGG-A", "AMT-AGG-B");
    }

    /**
     * 同日两笔买入后发生部分卖出：替换先买的一笔仍须沿用原批次的扣减顺序
     */
    @Test
    @DisplayName("同日两笔买入替换先买一笔仍按原批次扣减")
    void equivalentReplacementKeepsSameDayBatchOrder() {
        LocalDate buyDate = LocalDate.of(2026, 3, 21);
        manualBuy("100", "1", buyDate);
        manualBuy("50", "2", buyDate);
        List<Long> ids = manualBuyIds();
        Long firstManualId = ids.get(0);
        Long secondManualId = ids.get(1);
        Long firstHoldingId = holdingChangeMapper.selectOneById(firstManualId).getHoldingId();
        Long secondHoldingId = holdingChangeMapper.selectOneById(secondManualId).getHoldingId();
        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("30"));
        sell.setTradeDate(LocalDate.of(2026, 4, 21));
        holdingService.sell(sell);
        HoldingChange originalSell = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getChangeType, HoldingChangeType.SELL));
        assertThat(totalShares()).isEqualByComparingTo("120");
        assertThat(originalSell.getUnitPrice()).isEqualByComparingTo("1.0000");
        assertThat(originalSell.getBeforeShares()).isEqualByComparingTo("150");
        assertThat(originalSell.getAfterShares()).isEqualByComparingTo("120");

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(1, "SAME-DAY-BILL", "100", "1", buyDate)));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(firstManualId));
        request.setReplaceChangeRevisions(Map.of(firstManualId.toString(),
                manualPurger.revisionOf(holdingChangeMapper.selectOneById(firstManualId))));
        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(1);
        assertThat(totalShares()).isEqualByComparingTo("120");
        HoldingChange bill = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getTradeNo, "SAME-DAY-BILL"));
        assertThat(bill).isNotNull();
        assertThat(bill.getHoldingId()).isEqualTo(firstHoldingId);
        assertThat(holdingMapper.selectOneById(firstHoldingId).getShares()).isEqualByComparingTo("70");
        assertThat(holdingMapper.selectOneById(firstHoldingId).getCostPrice()).isEqualByComparingTo("1");
        HoldingChange second = holdingChangeMapper.selectOneById(secondManualId);
        assertThat(second.getHoldingId()).isEqualTo(secondHoldingId);
        assertThat(holdingMapper.selectOneById(secondHoldingId).getShares()).isEqualByComparingTo("50");
        assertThat(holdingMapper.selectOneById(secondHoldingId).getCostPrice()).isEqualByComparingTo("2");
        HoldingChange keptSell = holdingChangeMapper.selectOneById(originalSell.getId());
        assertThat(keptSell.getUnitPrice()).isEqualByComparingTo("1.0000");
        assertThat(keptSell.getBeforeShares()).isEqualByComparingTo("150");
        assertThat(keptSell.getAfterShares()).isEqualByComparingTo("120");
        assertThat(holdingChangeMapper.selectOneById(firstManualId)).isNull();
        assertThat(holdingChangeMapper.selectOneById(secondManualId)).isNotNull();
    }

    /**
     * 同日同额候选超过八组时，只确认前八对不能把第九笔账单当作独立交易入账
     */
    @Test
    @DisplayName("同日同额候选超过八组时未确认流水保持待确认")
    void truncatedCandidatesKeepPendingState() {
        LocalDate date = LocalDate.of(2026, 3, 23);
        for (int i = 0; i < 9; i++) {
            manualBuy("100", "1", date);
        }
        List<Long> ids = manualBuyIds();
        assertThat(ids).hasSize(9);
        List<HoldingImportRow> rows = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            rows.add(buyRow(i + 1, "NINE-" + (i + 1), "100", "1", date));
        }
        List<HoldingImportMatch> confirmed = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            confirmed.add(match(ids.get(i), List.of("NINE-" + (i + 1))));
        }
        HoldingImportRequest partial = new HoldingImportRequest();
        partial.setRows(rows);
        partial.setReplaceManual(Boolean.TRUE);
        partial.setReplaceChangeMatches(confirmed);

        var rejected = holdingImportService.importBatch(partial);

        assertThat(rejected.getImportedCount()).isZero();
        assertThat(rejected.getRows().get(0).getMessage()).isNotEmpty();
        assertThat(totalShares()).isEqualByComparingTo("900");
        assertThat(tradeNosOf(KEY)).isEmpty();
        assertThat(holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY))).hasSize(9);

        List<HoldingImportMatch> all = new ArrayList<>(confirmed);
        all.add(match(ids.get(8), List.of("NINE-9")));
        HoldingImportRequest full = new HoldingImportRequest();
        full.setRows(rows);
        full.setReplaceManual(Boolean.TRUE);
        full.setReplaceChangeMatches(all);
        var result = holdingImportService.importBatch(full);

        assertThat(result.getImportedCount()).isEqualTo(9);
        assertThat(totalShares()).isEqualByComparingTo("900");
        assertThat(tradeNosOf(KEY)).hasSize(9);
        assertThat(holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY))).hasSize(9);
        assertThat(holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getChangeType, HoldingChangeType.BUY))
                .stream().filter(row -> row.getTradeNo() == null || row.getTradeNo().isBlank())).isEmpty();
    }

    /**
     * 汇总候选被截断时，可见候选全部被认领也不能认定剩余手工流水无需确认
     */
    @Test
    @DisplayName("汇总候选被截断时未认领归属仍需确认")
    void truncatedAggregateCandidatesStayUnresolved() {
        LocalDate manualDate = LocalDate.of(2026, 5, 1);
        LocalDate billDate = LocalDate.of(2026, 7, 24);
        manualBuy("30", "1", manualDate);
        manualBuy("30", "1", manualDate);
        List<Long> ids = manualBuyIds();
        ensureNav("999951", billDate, "1");
        List<HoldingImportRow> rows = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            rows.add(amountRow(i + 1, "TRUNC-" + (i + 1), "10", billDate));
        }
        for (int i = 0; i < 4; i++) {
            rows.add(amountRow(i + 5, "TRUNC-" + (i + 5), "20", billDate));
        }
        // 9 组汇总候选只展示前 8 组；第二笔手工流水认领 10 元的三笔，使第一笔可见候选全部被占
        HoldingImportRequest partial = new HoldingImportRequest();
        partial.setRows(rows);
        partial.setReplaceManual(Boolean.TRUE);
        partial.setReplaceChangeMatches(List.of(match(ids.get(1),
                List.of("TRUNC-1", "TRUNC-2", "TRUNC-3"))));

        var rejected = holdingImportService.importBatch(partial);

        assertThat(rejected.getImportedCount()).isZero();
        assertThat(rejected.getRows().get(0).getMessage()).contains("未能全部确认");
        assertThat(totalShares()).isEqualByComparingTo("60");
        assertThat(tradeNosOf(KEY)).isEmpty();
        assertThat(holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .in(HoldingChange::getId, ids))).hasSize(2);

        HoldingImportRequest full = new HoldingImportRequest();
        full.setRows(rows);
        full.setReplaceManual(Boolean.TRUE);
        full.setReplaceChangeMatches(List.of(
                match(ids.get(0), List.of("TRUNC-4", "TRUNC-5")),
                match(ids.get(1), List.of("TRUNC-1", "TRUNC-2", "TRUNC-3"))));
        var result = holdingImportService.importBatch(full);

        assertThat(result.getImportedCount()).isEqualTo(8);
        assertThat(totalShares()).isEqualByComparingTo("120");
        assertThat(tradeNosOf(KEY)).hasSize(8);
        assertThat(holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .in(HoldingChange::getId, ids))).isEmpty();
    }

    /**
     * 流水先入库、批次主键后补的场景：替换后仍须沿用原买入实际使用的排序键
     */
    @Test
    @DisplayName("后补批次主键的旧流水替换后仍按原扣减顺序")
    void equivalentReplacementKeepsBackfilledBatchOrder() {
        LocalDate buyDate = LocalDate.of(2026, 3, 24);
        HoldingChange legacyBuy = new HoldingChange();
        legacyBuy.setVarietyKey(KEY);
        legacyBuy.setChangeType(HoldingChangeType.BUY);
        legacyBuy.setShares(new BigDecimal("100"));
        legacyBuy.setUnitPrice(BigDecimal.ONE);
        legacyBuy.setOpenDate(buyDate);
        legacyBuy.setRecordType(com.lilac.enums.HoldingRecordType.TRADE);
        legacyBuy.setSourceType(com.lilac.enums.HoldingSourceType.MANUAL);
        holdingChangeMapper.insertSelective(legacyBuy);
        Long legacyChangeId = legacyBuy.getId();
        manualBuy("50", "2", buyDate);
        List<Long> ids = manualBuyIds();
        assertThat(ids).contains(legacyChangeId);
        Long secondManualId = ids.stream().filter(id -> !id.equals(legacyChangeId))
                .findFirst().orElseThrow();
        Long secondHoldingId = holdingChangeMapper.selectOneById(secondManualId).getHoldingId();

        // 为无批次键的旧买入补建持仓，补出的批次主键晚于后买的批次
        ledgerReplayer.rebuild(KEY, ledgerReplayer.replay(ledgerReplayer.events(KEY)));
        Long backfilledHoldingId = holdingChangeMapper.selectOneById(legacyChangeId).getHoldingId();
        assertThat(backfilledHoldingId).isNotNull().isGreaterThan(secondHoldingId);
        assertThat(ledgerReplayer.reconciles(KEY)).isTrue();

        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("30"));
        sell.setTradeDate(LocalDate.of(2026, 4, 24));
        holdingService.sell(sell);
        HoldingChange originalSell = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getChangeType, HoldingChangeType.SELL));
        assertThat(totalShares()).isEqualByComparingTo("120");
        assertThat(originalSell.getUnitPrice()).isEqualByComparingTo("1.0000");
        assertThat(originalSell.getBeforeShares()).isEqualByComparingTo("150");
        assertThat(originalSell.getAfterShares()).isEqualByComparingTo("120");

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(1, "BACKFILL-BILL", "100", "1", buyDate)));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(legacyChangeId));
        request.setReplaceChangeRevisions(Map.of(legacyChangeId.toString(),
                manualPurger.revisionOf(holdingChangeMapper.selectOneById(legacyChangeId))));
        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(1);
        assertThat(totalShares()).isEqualByComparingTo("120");
        HoldingChange bill = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY).eq(HoldingChange::getTradeNo, "BACKFILL-BILL"));
        assertThat(bill).isNotNull();
        assertThat(bill.getHoldingId()).isEqualTo(backfilledHoldingId);
        assertThat(bill.getReplayOrder()).isNotNull();
        assertThat(holdingMapper.selectOneById(backfilledHoldingId).getShares()).isEqualByComparingTo("70");
        assertThat(holdingMapper.selectOneById(secondHoldingId).getShares()).isEqualByComparingTo("50");
        assertThat(holdingMapper.selectOneById(secondHoldingId).getCostPrice()).isEqualByComparingTo("2");
        HoldingChange keptSell = holdingChangeMapper.selectOneById(originalSell.getId());
        assertThat(keptSell.getUnitPrice()).isEqualByComparingTo("1.0000");
        assertThat(keptSell.getBeforeShares()).isEqualByComparingTo("150");
        assertThat(keptSell.getAfterShares()).isEqualByComparingTo("120");
        assertThat(holdingChangeMapper.selectOneById(legacyChangeId)).isNull();
        assertThat(holdingChangeMapper.selectOneById(secondManualId)).isNotNull();
    }

    /**
     * 造一条只带金额的买入导入行
     *
     * @param seq     行内序号
     * @param tradeNo 交易号
     * @param amount  金额
     * @param date    成交日
     * @return 导入行
     */
    private HoldingImportRow amountRow(int seq, String tradeNo, String amount, LocalDate date) {
        HoldingImportRow row = new HoldingImportRow();
        row.setSeq(seq);
        row.setVarietyKey(KEY);
        row.setAction("BUY");
        row.setAmount(new BigDecimal(amount));
        row.setTradeDate(date);
        row.setTradeNo(tradeNo);
        return row;
    }

    /**
     * 构造一条显式对应关系并带上当前预览版本
     *
     * @param changeId 原手工流水主键
     * @param tradeNos 对应的账单交易号
     * @return 显式映射
     */
    private HoldingImportMatch match(Long changeId, List<String> tradeNos) {
        HoldingImportMatch match = new HoldingImportMatch();
        match.setChangeId(String.valueOf(changeId));
        match.setRevision(manualPurger.revisionOf(holdingChangeMapper.selectOneById(changeId)));
        match.setTradeNos(tradeNos);
        return match;
    }

    /**
     * 取该品种全部手工买入流水主键，按主键升序
     *
     * @return 手工流水主键
     */
    private List<Long> manualBuyIds() {
        return holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                        .eq(HoldingChange::getVarietyKey, KEY)
                        .eq(HoldingChange::getChangeType, HoldingChangeType.BUY)
                        .orderBy(HoldingChange::getId, true))
                .stream().filter(row -> row.getTradeNo() == null || row.getTradeNo().isBlank())
                .map(HoldingChange::getId).toList();
    }

    /**
     * 取该品种带交易号的流水交易号
     *
     * @return 交易号列表
     */
    private List<String> tradeNosOf(String varietyKey) {
        return holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                        .eq(HoldingChange::getVarietyKey, varietyKey)).stream()
                .map(HoldingChange::getTradeNo).filter(Objects::nonNull).toList();
    }

    /**
     * 补一条测试用净值，保证金额折份额可确定地计算
     *
     * @param code 基金代码
     * @param date 净值日期
     * @param nav  单位净值
     */
    private void ensureNav(String code, LocalDate date, String nav) {
        FundNetWorth existing = fundNetWorthMapper.selectOneByQuery(QueryWrapper.create()
                .eq(FundNetWorth::getFundCode, code).eq(FundNetWorth::getNetWorthDate, date));
        if (existing != null) {
            return;
        }
        FundNetWorth point = new FundNetWorth();
        point.setFundCode(code);
        point.setNetWorthDate(date);
        point.setUnitNetWorth(new BigDecimal(nav));
        fundNetWorthMapper.insertSelective(point);
    }

    /**
     * 造一条带序号的导入行
     *
     * @param seq     行内序号
     * @param tradeNo 交易号
     * @param shares  份额
     * @param cost    净值
     * @param date    成交日
     * @return 导入行
     */
    private HoldingImportRow buyRow(int seq, String tradeNo, String shares, String cost, LocalDate date) {
        HoldingImportRow row = buyRow(tradeNo, shares, cost, date);
        row.setSeq(seq);
        return row;
    }

    /**
     * 构造同一组订单的无替换重试请求
     */
    private HoldingImportRequest requestForRetry(HoldingImportRequest previous) {
        HoldingImportRequest retry = new HoldingImportRequest();
        retry.setRows(previous.getRows());
        return retry;
    }

    /**
     * 注册独立品种并录入同样的手工买入
     */
    private String addVarietyAndBuy(String code, LocalDate date) {
        Variety variety = new Variety();
        variety.setVarietyKey("OF:" + code);
        variety.setVarietyCode(code);
        variety.setVarietyName("手工替换测试 " + code);
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(variety.getVarietyKey());
        buy.setOpenDate(date);
        buy.setCostPrice(BigDecimal.ONE);
        buy.setShares(new BigDecimal("200"));
        holdingService.buy(buy);
        return variety.getVarietyKey();
    }

    /**
     * 附上用户预览时读到的原手工流水版本
     */
    private void confirmReplacement(HoldingImportRequest request, Long id) {
        request.setReplaceChangeIds(List.of(id));
        request.setReplaceChangeRevisions(Map.of(id.toString(), manualPurger.revisionOf(holdingChangeMapper.selectOneById(id))));
    }

    /**
     * 同品种存在待复核撤销关联时，明确选中手工流水也不能替换
     */
    @Test
    @DisplayName("待复核撤销关联阻止导入替换")
    void unresolvedRevocationBlocksImportReplacement() {
        manualBuy("22.09", "1.3581", LocalDate.of(2026, 10, 29));
        Long manualId = manualChangeId();
        HoldingChange marker = new HoldingChange();
        marker.setVarietyKey(KEY);
        marker.setChangeType(HoldingChangeType.BUY);
        marker.setRecordType(com.lilac.enums.HoldingRecordType.REVOCATION);
        marker.setSourceType(com.lilac.enums.HoldingSourceType.SYSTEM);
        marker.setShares(new BigDecimal("22.09"));
        marker.setUnitPrice(new BigDecimal("1.3581"));
        marker.setAfterShares(new BigDecimal("22.09"));
        marker.setRelatedChangeId(987654321L);
        marker.setOpenDate(LocalDate.of(2026, 10, 30));
        holdingChangeMapper.insertSelective(marker);
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(NO_A, "14.75", "1.3556", LocalDate.of(2026, 7, 24))));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(manualId));

        var result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows()).allMatch(row -> Boolean.FALSE.equals(row.getSuccess()));
        assertThat(result.getRows().get(0).getMessage()).contains("待复核撤销关联");
        assertThat(totalShares()).isEqualByComparingTo("22.09");
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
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
     * 取当前品种唯一手工买入流水主键
     *
     * @return 手工流水主键
     */
    private Long manualChangeId() {
        return holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)
                .eq(HoldingChange::getChangeType, HoldingChangeType.BUY))
                .stream().filter(row -> row.getTradeNo() == null || row.getTradeNo().isBlank())
                .map(HoldingChange::getId).findFirst().orElseThrow();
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
