package com.lilac.domain.ledger;

import com.lilac.domain.entity.HoldingChange;
import com.lilac.enums.HoldingRecordType;
import com.lilac.enums.HoldingSourceType;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * 持仓留痕统一分类入口，优先使用结构化字段，旧记录按生成的备注格式兼容识别
 */
@Component
public class HoldingChangeClassifier {

    private static final Pattern LEGACY_CORRECTION_BATCH =
            Pattern.compile("^更正批次 \\d+：");
    private static final Pattern LEGACY_CORRECTION_SELL =
            Pattern.compile("^更正卖出记录 \\d+：");
    private static final Pattern LEGACY_REVOCATION =
            Pattern.compile("^撤销录入错误的批次 \\d+（");
    private static final String[] LEGACY_AUDIT_PREFIXES = {
            "更正批次", "更正卖出记录", "撤销录入错误的批次"
    };

    /**
     * 返回一条留痕的结构化分类，旧记录缺失字段时按兼容规则补齐
     *
     * @param change 持仓留痕
     * @return 分类结果
     */
    public Classification classify(HoldingChange change) {
        HoldingRecordType storedType = change == null ? null : change.getRecordType();
        if (storedType != null && storedType != HoldingRecordType.UNKNOWN) {
            return new Classification(storedType,
                    change.getSourceType() == null ? HoldingSourceType.UNKNOWN : change.getSourceType(),
                    change.getRelatedChangeId(), false);
        }
        String note = change == null || change.getNote() == null ? "" : change.getNote();
        Classification correction = legacyAudit(note, LEGACY_CORRECTION_BATCH, HoldingRecordType.CORRECTION);
        if (correction != null) {
            return correction;
        }
        correction = legacyAudit(note, LEGACY_CORRECTION_SELL, HoldingRecordType.CORRECTION);
        if (correction != null) {
            return correction;
        }
        correction = legacyAudit(note, LEGACY_REVOCATION, HoldingRecordType.REVOCATION);
        if (correction != null) {
            return correction;
        }
        if (startsWithAuditPrefix(note) || storedType == HoldingRecordType.UNKNOWN) {
            return new Classification(HoldingRecordType.UNKNOWN, HoldingSourceType.UNKNOWN, null, true);
        }
        HoldingSourceType source = change != null && change.getSourceType() != null
                ? change.getSourceType()
                : legacyTradeSource(change);
        return new Classification(HoldingRecordType.TRADE, source, null, false);
    }

    /**
     * 按旧系统生成的固定格式识别审计说明，旧格式关联不强行猜成原始留痕主键
     *
     * @param note 备注
     * @param pattern 旧格式
     * @param type 对应记录用途
     * @return 命中返回分类，否则 null
     */
    private Classification legacyAudit(String note, Pattern pattern, HoldingRecordType type) {
        if (!pattern.matcher(note).find()) {
            return null;
        }
        return new Classification(type, HoldingSourceType.SYSTEM, null, false);
    }

    /**
     * 判断备注是否以旧审计说明开头，这类无法确定用途的记录需要复核
     *
     * @param note 备注
     * @return 以旧审计前缀开头返回 true
     */
    private boolean startsWithAuditPrefix(String note) {
        for (String prefix : LEGACY_AUDIT_PREFIXES) {
            if (note.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 推断旧真实交易的来源，有交易号视为支付宝导入，其余保留未知
     *
     * @param change 留痕
     * @return 来源
     */
    private HoldingSourceType legacyTradeSource(HoldingChange change) {
        if (change == null) {
            return HoldingSourceType.UNKNOWN;
        }
        String tradeNo = change.getTradeNo();
        return tradeNo == null || tradeNo.isBlank() ? HoldingSourceType.UNKNOWN : HoldingSourceType.ALIPAY_IMPORT;
    }

    /**
     * 单条留痕的用途、来源、关联原交易与复核标记
     */
    public record Classification(HoldingRecordType recordType, HoldingSourceType sourceType,
                                 Long relatedChangeId, boolean needsReview) {

        /**
         * 是否为可参与回放与编辑的真实交易
         *
         * @return 真实交易返回 true
         */
        public boolean isTrade() {
            return recordType == HoldingRecordType.TRADE;
        }
    }
}
