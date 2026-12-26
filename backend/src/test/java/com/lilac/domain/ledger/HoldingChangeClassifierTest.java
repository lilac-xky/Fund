package com.lilac.domain.ledger;

import com.lilac.domain.entity.HoldingChange;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingRecordType;
import com.lilac.enums.HoldingSourceType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 持仓留痕分类测试，覆盖结构化字段优先级与旧备注兼容边界
 */
class HoldingChangeClassifierTest {

    private final HoldingChangeClassifier classifier = new HoldingChangeClassifier();

    /**
     * 结构化真实交易即使备注含更正字样也保持可回放、可编辑
     */
    @Test
    @DisplayName("结构化真实交易不受备注关键词影响")
    void structuredTradeIgnoresKeywordsInNote() {
        HoldingChange change = new HoldingChange();
        change.setChangeType(HoldingChangeType.BUY);
        change.setRecordType(HoldingRecordType.TRADE);
        change.setSourceType(HoldingSourceType.MANUAL);
        change.setNote("补录原始批次 123：更正批次 说明只是用户备注");

        HoldingChangeClassifier.Classification result = classifier.classify(change);

        assertThat(result.recordType()).isEqualTo(HoldingRecordType.TRADE);
        assertThat(result.sourceType()).isEqualTo(HoldingSourceType.MANUAL);
        assertThat(result.isTrade()).isTrue();
        assertThat(result.needsReview()).isFalse();
    }

    /**
     * 旧系统生成的三种审计说明按固定格式识别为系统记录
     */
    @Test
    @DisplayName("旧审计说明按固定格式识别")
    void legacyGeneratedAuditNotesAreRecognized() {
        HoldingChange batchFix = legacy("更正批次 123：100 份 @ 1 元/份（建仓 2026-01-01）→ 120 份");
        HoldingChange sellFix = legacy("更正卖出记录 456：日期 2026-01-02 → 2026-01-03，净值 1.0 → 1.1");
        HoldingChange revoke = legacy("撤销录入错误的批次 123（100 份 @ 1 元/份，买入 2026-01-01）");

        assertThat(classifier.classify(batchFix).recordType()).isEqualTo(HoldingRecordType.CORRECTION);
        assertThat(classifier.classify(sellFix).recordType()).isEqualTo(HoldingRecordType.CORRECTION);
        assertThat(classifier.classify(revoke).recordType()).isEqualTo(HoldingRecordType.REVOCATION);
        assertThat(classifier.classify(batchFix).sourceType()).isEqualTo(HoldingSourceType.SYSTEM);
        assertThat(classifier.classify(batchFix).needsReview()).isFalse();
        assertThat(classifier.classify(batchFix).relatedChangeId()).isNull();
    }

    /**
     * 前缀像审计说明但格式不完整时列为待复核，不猜成真实交易
     */
    @Test
    @DisplayName("不完整的旧审计前缀列为待复核")
    void incompleteLegacyAuditNeedsReview() {
        HoldingChange change = legacy("更正批次 这笔是手工填写的说明");

        HoldingChangeClassifier.Classification result = classifier.classify(change);

        assertThat(result.recordType()).isEqualTo(HoldingRecordType.UNKNOWN);
        assertThat(result.needsReview()).isTrue();
        assertThat(result.isTrade()).isFalse();
    }

    /**
     * 备注包含关键词但不在前缀中的旧真实买入仍按交易回放
     */
    @Test
    @DisplayName("旧真实买入备注含关键词仍为交易")
    void legacyTradeWithKeywordInsideNoteIsTrade() {
        HoldingChange change = legacy("补录原始批次 123：更正批次 说明只是备注");
        change.setTradeNo("IMP-001");

        HoldingChangeClassifier.Classification result = classifier.classify(change);

        assertThat(result.recordType()).isEqualTo(HoldingRecordType.TRADE);
        assertThat(result.sourceType()).isEqualTo(HoldingSourceType.ALIPAY_IMPORT);
        assertThat(result.needsReview()).isFalse();
    }

    /**
     * 无交易号的旧真实交易来源保留未知，不批量猜成手工
     */
    @Test
    @DisplayName("旧真实交易缺少来源时保留未知")
    void legacyTradeWithoutSourceIsUnknown() {
        HoldingChangeClassifier.Classification result = classifier.classify(legacy("旧手工买入备注"));

        assertThat(result.recordType()).isEqualTo(HoldingRecordType.TRADE);
        assertThat(result.sourceType()).isEqualTo(HoldingSourceType.UNKNOWN);
    }

    /**
     * 构造一条没有结构化字段的旧留痕
     *
     * @param note 旧备注
     * @return 留痕
     */
    private HoldingChange legacy(String note) {
        HoldingChange change = new HoldingChange();
        change.setChangeType(HoldingChangeType.BUY);
        change.setNote(note);
        return change;
    }
}
