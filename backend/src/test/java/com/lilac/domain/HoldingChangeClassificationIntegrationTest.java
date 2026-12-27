package com.lilac.domain;

import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingBatchUpdateRequest;
import com.lilac.domain.dto.holding.HoldingChangeQueryRequest;
import com.lilac.domain.dto.holding.HoldingChangeRevokeRequest;
import com.lilac.domain.dto.holding.HoldingChangeUpdateRequest;
import com.lilac.domain.dto.holding.HoldingQueryRequest;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.Holding;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.ledger.HoldingLedgerReplayer;
import com.lilac.domain.vo.HoldingChangeVO;
import com.lilac.enums.FundCategory;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingRecordType;
import com.lilac.enums.HoldingSourceType;
import com.lilac.enums.HoldingStatus;
import com.lilac.enums.VarietyType;
import com.lilac.exception.BusinessException;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.HoldingMapper;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 持仓留痕分类集成测试，核对真实交易、审计更正、撤销说明与旧数据兼容
 */
@SpringBootTest
@Transactional
class HoldingChangeClassificationIntegrationTest {

    private static final String KEY = "OF:999951";
    private static final LocalDate BUY_DATE = LocalDate.of(2026, 1, 5);

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private HoldingLedgerReplayer ledgerReplayer;

    @Autowired
    private HoldingMapper holdingMapper;

    @Autowired
    private HoldingChangeMapper holdingChangeMapper;

    @Autowired
    private VarietyMapper varietyMapper;

    /**
     * 清空共享持仓数据并准备一个独立测试品种
     */
    @BeforeEach
    void setUp() {
        holdingChangeMapper.deleteByQuery(QueryWrapper.create().where("1 = 1"));
        holdingMapper.deleteByQuery(QueryWrapper.create().where("1 = 1"));
        varietyMapper.deleteByQuery(QueryWrapper.create().eq(Variety::getVarietyKey, KEY));
        Variety variety = new Variety();
        variety.setVarietyKey(KEY);
        variety.setVarietyCode("999951");
        variety.setVarietyName("结构化留痕测试基金C");
        variety.setVarietyType(VarietyType.OF);
        variety.setCategory(FundCategory.STOCK);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }

    /**
     * 真实买入即使备注含关键词也可编辑，更正说明只追加并关联原交易
     */
    @Test
    @DisplayName("备注含关键词的真实交易仍可编辑并追加结构化更正")
    void realTradeWithKeywordsRemainsEditable() {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setShares(new BigDecimal("100"));
        buy.setCostPrice(new BigDecimal("1.0000"));
        buy.setOpenDate(BUY_DATE);
        buy.setNote("补录原始批次 123：更正批次只是用户填写的备注");
        holdingService.buy(buy);
        HoldingChangeVO original = changes().get(0);
        assertThat(original.getRecordType()).isEqualTo(HoldingRecordType.TRADE);
        assertThat(original.getSourceType()).isEqualTo(HoldingSourceType.MANUAL);
        assertThat(original.getNeedsReview()).isFalse();

        HoldingChangeUpdateRequest fix = new HoldingChangeUpdateRequest();
        fix.setId(original.getId());
        fix.setShares(new BigDecimal("120"));
        fix.setUnitPrice(new BigDecimal("1.1000"));
        fix.setTradeDate(BUY_DATE.plusDays(1));
        holdingService.updateSellChange(fix);

        List<HoldingChangeVO> rows = changes();
        assertThat(rows).hasSize(2);
        HoldingChangeVO correction = rows.stream()
                .filter(row -> row.getRecordType() == HoldingRecordType.CORRECTION).findFirst().orElseThrow();
        HoldingChangeVO trade = rows.stream()
                .filter(row -> row.getRecordType() == HoldingRecordType.TRADE).findFirst().orElseThrow();
        assertThat(trade.getId()).isEqualTo(original.getId());
        assertThat(trade.getShares()).isEqualByComparingTo("120");
        assertThat(correction.getSourceType()).isEqualTo(HoldingSourceType.SYSTEM);
        assertThat(correction.getRelatedChangeId()).isEqualTo(original.getId());
        assertThat(correction.getNeedsReview()).isFalse();

        HoldingChangeUpdateRequest auditEdit = new HoldingChangeUpdateRequest();
        auditEdit.setId(correction.getId());
        auditEdit.setTradeDate(BUY_DATE.plusDays(2));
        assertThatThrownBy(() -> holdingService.updateSellChange(auditEdit))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不能更正");
        HoldingChangeRevokeRequest auditDelete = new HoldingChangeRevokeRequest();
        auditDelete.setId(correction.getId());
        assertThatThrownBy(() -> holdingService.deleteChange(auditDelete))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不能删除");
    }

    /**
     * 撤销批次保留原交易并追加说明，回放排除被撤销的买入
     */
    @Test
    @DisplayName("撤销追加结构化说明并排除原交易")
    void revocationKeepsAuditTrailAndExcludesOriginalTrade() {
        HoldingChange original = buyOne();

        HoldingChangeRevokeRequest revoke = new HoldingChangeRevokeRequest();
        revoke.setId(holdingId());
        assertThat(holdingService.revokeBatch(revoke)).isTrue();

        List<HoldingChangeVO> rows = changes();
        assertThat(rows).hasSize(2);
        HoldingChangeVO audit = rows.stream()
                .filter(row -> row.getRecordType() == HoldingRecordType.REVOCATION).findFirst().orElseThrow();
        assertThat(audit.getRelatedChangeId()).isEqualTo(original.getId());
        assertThat(audit.getSourceType()).isEqualTo(HoldingSourceType.SYSTEM);
        assertThat(audit.getShares()).isEqualByComparingTo("100");
        assertThat(rows.stream().filter(row -> row.getRecordType() == HoldingRecordType.TRADE))
                .extracting(HoldingChangeVO::getId).containsExactly(original.getId());
        HoldingQueryRequest held = new HoldingQueryRequest();
        held.setStatus(HoldingStatus.HOLDING);
        assertThat(holdingService.listHolding(held)).isEmpty();
        assertThat(ledgerReplayer.events(KEY)).isEmpty();

        HoldingChangeRevokeRequest deleteAudit = new HoldingChangeRevokeRequest();
        deleteAudit.setId(audit.getId());
        assertThatThrownBy(() -> holdingService.deleteChange(deleteAudit))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不能删除");
    }

    /**
     * 撤销 1000 份后重新买入并卖出 500 份，有效统计只保留后续 500 份，历史仍可追溯
     */
    @Test
    @DisplayName("撤销后的原交易不参与有效统计")
    void revokedOriginalIsExcludedFromEffectiveTradeConsumers() {
        HoldingBuyRequest firstBuy = buyRequest("1000");
        holdingService.buy(firstBuy);
        HoldingChange original = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)).get(0);
        HoldingChangeRevokeRequest revoke = new HoldingChangeRevokeRequest();
        revoke.setId(holdingId());
        holdingService.revokeBatch(revoke);

        holdingService.buy(buyRequest("500"));
        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("500"));
        holdingService.sell(sell);

        List<HoldingChange> all = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)
                .orderBy(HoldingChange::getId, true));
        var classifier = new com.lilac.domain.ledger.HoldingChangeClassifier();
        // 单条分类本身仍只说明用途，必须经整组关联解析才能排除已撤销原交易
        assertThat(classifier.classify(original).isTrade()).isTrue();
        var classified = classifier.resolve(all);
        assertThat(classified).anySatisfy(item -> {
            assertThat(item.change().getId()).isEqualTo(original.getId());
            assertThat(item.isEffectiveTrade()).isFalse();
        });
        assertThat(classified.stream().filter(item -> item.isEffectiveTrade()).map(item -> item.change().getId()))
                .hasSize(2).doesNotContain(original.getId());

        var replay = ledgerReplayer.replay(ledgerReplayer.events(KEY));
        assertThat(replay.conflict()).isNull();
        assertThat(replay.batches().stream().map(batch -> batch.remaining())
                .reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(BigDecimal.ZERO);
        var closed = holdingService.closed().stream().filter(row -> KEY.equals(row.getVarietyKey()))
                .findFirst().orElseThrow();
        assertThat(closed.getBuySharesTotal()).isEqualByComparingTo("500");
        assertThat(closed.getSellSharesTotal()).isEqualByComparingTo("500");

        HoldingChangeQueryRequest buyOnly = new HoldingChangeQueryRequest();
        buyOnly.setVarietyKey(KEY);
        buyOnly.setChangeType(HoldingChangeType.BUY);
        assertThat(changes(buyOnly)).anySatisfy(row -> {
            assertThat(row.getId()).isEqualTo(original.getId());
            assertThat(row.getEffective()).isFalse();
        });
        HoldingChangeUpdateRequest editOriginal = new HoldingChangeUpdateRequest();
        editOriginal.setId(original.getId());
        editOriginal.setTradeDate(BUY_DATE.plusDays(2));
        assertThatThrownBy(() -> holdingService.updateSellChange(editOriginal))
                .isInstanceOf(BusinessException.class).hasMessageContaining("已撤销");
    }

    /**
     * 同品种存在误指真实卖出的待复核撤销时，破坏性更正/删除暂停但原卖出继续有效
     */
    @Test
    @DisplayName("待复核撤销关联阻止同品种破坏性操作且不回滚已卖份额")
    void unresolvedRevocationBlocksDestructiveEdits() {
        HoldingBuyRequest buy = buyRequest("200");
        holdingService.buy(buy);
        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("100"));
        holdingService.sell(sell);
        List<HoldingChange> rows = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY));
        HoldingChange sellChange = rows.stream()
                .filter(row -> row.getChangeType() == HoldingChangeType.SELL).findFirst().orElseThrow();
        HoldingChange marker = new HoldingChange();
        marker.setVarietyKey(KEY);
        marker.setChangeType(HoldingChangeType.BUY);
        marker.setRecordType(HoldingRecordType.REVOCATION);
        marker.setSourceType(HoldingSourceType.SYSTEM);
        marker.setShares(new BigDecimal("100"));
        marker.setUnitPrice(new BigDecimal("1.0000"));
        marker.setOpenDate(BUY_DATE.plusDays(1));
        marker.setRelatedChangeId(sellChange.getId());
        marker.setNote("撤销说明误指真实卖出");
        holdingChangeMapper.insertSelective(marker);

        HoldingChangeUpdateRequest editSell = new HoldingChangeUpdateRequest();
        editSell.setId(sellChange.getId());
        editSell.setTradeDate(BUY_DATE.plusDays(2));
        assertThatThrownBy(() -> holdingService.updateSellChange(editSell))
                .isInstanceOf(BusinessException.class).hasMessageContaining("待复核");
        HoldingChangeRevokeRequest deleteSell = new HoldingChangeRevokeRequest();
        deleteSell.setId(sellChange.getId());
        assertThatThrownBy(() -> holdingService.deleteChange(deleteSell))
                .isInstanceOf(BusinessException.class).hasMessageContaining("待复核");
        HoldingChangeRevokeRequest revoke = new HoldingChangeRevokeRequest();
        revoke.setId(holdingId());
        assertThatThrownBy(() -> holdingService.revokeBatch(revoke))
                .isInstanceOf(BusinessException.class).hasMessageContaining("待复核");
        HoldingBatchUpdateRequest editBatch = new HoldingBatchUpdateRequest();
        editBatch.setId(holdingId());
        editBatch.setShares(new BigDecimal("200"));
        editBatch.setCostPrice(BigDecimal.ONE);
        assertThatThrownBy(() -> holdingService.updateBatch(editBatch))
                .isInstanceOf(BusinessException.class).hasMessageContaining("待复核");
        assertThatThrownBy(() -> holdingService.buy(buyRequest("100")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("待复核");
        assertThat(holdingMapper.selectOneById(holdingId()).getShares()).isEqualByComparingTo("100");
        assertThat(ledgerReplayer.events(KEY)).hasSize(2);
    }

    /**
     * 带交易号的真实买入记为支付宝导入，手工买入记为手工来源
     */
    @Test
    @DisplayName("真实交易显式记录来源渠道")
    void realTradesRecordSourceType() {
        HoldingBuyRequest imported = new HoldingBuyRequest();
        imported.setVarietyKey(KEY);
        imported.setShares(new BigDecimal("10"));
        imported.setCostPrice(new BigDecimal("1.0000"));
        imported.setOpenDate(BUY_DATE);
        imported.setTradeNo("IMP-0001");
        holdingService.buy(imported);
        HoldingBuyRequest manual = new HoldingBuyRequest();
        manual.setVarietyKey(KEY);
        manual.setShares(new BigDecimal("5"));
        manual.setCostPrice(new BigDecimal("1.1000"));
        manual.setOpenDate(BUY_DATE.plusDays(1));
        holdingService.buy(manual);

        List<HoldingChangeVO> rows = changes();
        assertThat(rows).extracting(HoldingChangeVO::getSourceType)
                .containsExactlyInAnyOrder(HoldingSourceType.ALIPAY_IMPORT, HoldingSourceType.MANUAL);
        assertThat(rows).allMatch(row -> row.getRecordType() == HoldingRecordType.TRADE);
    }

    /**
     * 旧记录通过统一分类入口补齐用途，无法判定的前缀行标记待复核且不参与回放
     */
    @Test
    @DisplayName("旧留痕兼容分类并列出待复核记录")
    void legacyRowsAreClassifiedAndMarkedForReview() {
        insertLegacy(HoldingChangeType.BUY, "10", "补录原始批次 123：更正批次 仅为备注", null);
        insertLegacy(HoldingChangeType.BUY, "20", "更正批次 321：10 份 → 20 份", 321L);
        insertLegacy(HoldingChangeType.BUY, "30", "更正批次 手工备注格式不完整", 322L);
        insertLegacy(HoldingChangeType.SELL, "20", "撤销录入错误的批次 321（20 份 @ 1 元/份，买入 2026-01-05）", 321L);

        List<HoldingChangeVO> rows = changes();

        assertThat(rows).anySatisfy(row -> {
            assertThat(row.getNote()).contains("仅为备注");
            assertThat(row.getRecordType()).isEqualTo(HoldingRecordType.TRADE);
            assertThat(row.getSourceType()).isEqualTo(HoldingSourceType.UNKNOWN);
            assertThat(row.getNeedsReview()).isFalse();
        });
        assertThat(rows).anySatisfy(row -> {
            assertThat(row.getNote()).startsWith("更正批次 321：");
            assertThat(row.getRecordType()).isEqualTo(HoldingRecordType.CORRECTION);
            assertThat(row.getSourceType()).isEqualTo(HoldingSourceType.SYSTEM);
            assertThat(row.getNeedsReview()).isFalse();
        });
        assertThat(rows).anySatisfy(row -> {
            assertThat(row.getNote()).contains("格式不完整");
            assertThat(row.getRecordType()).isEqualTo(HoldingRecordType.UNKNOWN);
            assertThat(row.getNeedsReview()).isTrue();
        });
        assertThat(rows).anyMatch(row -> row.getRecordType() == HoldingRecordType.REVOCATION);
        assertThat(ledgerReplayer.events(KEY)).hasSize(1);
    }

    /**
     * 写入一笔真实买入
     *
     * @return 原始买入留痕
     */
    private HoldingChange buyOne() {
        holdingService.buy(buyRequest("100"));
        return holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, KEY)).get(0);
    }

    /**
     * 构造指定份额的测试买入请求
     *
     * @param shares 份额
     * @return 买入请求
     */
    private HoldingBuyRequest buyRequest(String shares) {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setShares(new BigDecimal(shares));
        buy.setCostPrice(new BigDecimal("1.0000"));
        buy.setOpenDate(BUY_DATE);
        return buy;
    }

    /**
     * 取当前测试品种唯一持仓批次的主键
     *
     * @return 批次主键
     */
    private Long holdingId() {
        return holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getVarietyKey, KEY)).get(0).getId();
    }

    /**
     * 取当前测试品种的变动历史视图
     *
     * @return 变动历史
     */
    private List<HoldingChangeVO> changes() {
        HoldingChangeQueryRequest query = new HoldingChangeQueryRequest();
        query.setVarietyKey(KEY);
        return changes(query);
    }

    /**
     * 按指定条件取当前测试品种的变动历史视图
     *
     * @param query 查询条件
     * @return 变动历史
     */
    private List<HoldingChangeVO> changes(HoldingChangeQueryRequest query) {
        return holdingService.listChanges(query);
    }

    /**
     * 写入一条不带结构化字段的旧版留痕
     *
     * @param type      买卖类型
     * @param shares    份额
     * @param note      旧备注
     * @param holdingId 批次主键，可为空
     */
    private void insertLegacy(HoldingChangeType type, String shares, String note, Long holdingId) {
        HoldingChange row = new HoldingChange();
        row.setVarietyKey(KEY);
        row.setChangeType(type);
        row.setShares(new BigDecimal(shares));
        row.setUnitPrice(new BigDecimal("1.0000"));
        row.setAfterShares(new BigDecimal(shares));
        row.setOpenDate(BUY_DATE);
        row.setHoldingId(holdingId);
        row.setNote(note);
        holdingChangeMapper.insertSelective(row);
    }
}
