package com.lilac.domain.ledger;

import com.lilac.domain.entity.HoldingChange;
import com.lilac.enums.HoldingRecordType;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingSourceType;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
     * 解析一组留痕中的撤销关联并返回有效交易判断，调用方需传入同品种或全量完整流水
     *
     * @param changes 未经日期、类型或分页截断的流水
     * @return 与输入顺序一致的分类及有效性结果
     */
    public List<ResolvedChange> resolve(List<HoldingChange> changes) {
        List<HoldingChange> rows = changes == null ? List.of() : changes;
        List<Classification> classifications = rows.stream().map(this::classify).toList();
        Map<Long, Integer> indexById = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            HoldingChange row = rows.get(i);
            if (row.getId() != null) {
                indexById.put(row.getId(), i);
            }
        }
        Set<Integer> revokedIndexes = new HashSet<>();
        Set<Integer> reviewIndexes = new HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            Classification revocation = classifications.get(i);
            if (revocation.recordType() != HoldingRecordType.REVOCATION) {
                continue;
            }
            HoldingChange marker = rows.get(i);
            Integer targetIndex = revocationTarget(rows, classifications, indexById, i, marker, revocation);
            if (targetIndex == null) {
                reviewIndexes.add(i);
            } else {
                revokedIndexes.add(targetIndex);
            }
        }
        List<ResolvedChange> result = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            Classification classification = classifications.get(i);
            boolean effective = classification.isTrade() && !revokedIndexes.contains(i);
            boolean needsReview = classification.needsReview() || reviewIndexes.contains(i);
            result.add(new ResolvedChange(rows.get(i), classification, effective, needsReview));
        }
        return result;
    }

    /**
     * 定位撤销说明指向的原始有效买入，优先使用明确的关联留痕主键
     *
     * @param rows            全部流水
     * @param classifications 对应分类
     * @param indexById       流水主键到下标
     * @param markerIndex     撤销说明下标
     * @param marker          撤销说明
     * @param classification  撤销说明分类
     * @return 原交易下标，无法唯一确认返回 null
     */
    private Integer revocationTarget(List<HoldingChange> rows, List<Classification> classifications,
                                     Map<Long, Integer> indexById, int markerIndex, HoldingChange marker,
                                     Classification classification) {
        if (classification.relatedChangeId() != null) {
            Integer index = indexById.get(classification.relatedChangeId());
            return validTarget(rows, classifications, marker, markerIndex, index) ? index : null;
        }
        Integer matched = null;
        if (marker.getHoldingId() != null) {
            for (int i = 0; i < rows.size(); i++) {
                HoldingChange candidate = rows.get(i);
                if (i != markerIndex && candidate.getHoldingId() != null
                        && candidate.getHoldingId().equals(marker.getHoldingId())
                        && classifications.get(i).isTrade() && validTarget(rows, classifications, marker, markerIndex, i)) {
                    if (matched != null) {
                        return null;
                    }
                    matched = i;
                }
            }
        }
        return matched;
    }

    /**
     * 判断候选原交易是否与撤销说明同品种且用途为真实交易
     *
     * @param rows            全部流水
     * @param classifications 对应分类
     * @param marker          撤销说明
     * @param markerIndex     撤销说明下标
     * @param candidateIndex  候选下标
     * @return 可唯一确认返回 true
     */
    private boolean validTarget(List<HoldingChange> rows, List<Classification> classifications,
                                HoldingChange marker, int markerIndex, Integer candidateIndex) {
        if (candidateIndex == null || candidateIndex == markerIndex) {
            return false;
        }
        HoldingChange target = rows.get(candidateIndex);
        if (target.getChangeType() != HoldingChangeType.BUY
                || marker.getVarietyKey() == null
                || !marker.getVarietyKey().equals(target.getVarietyKey())) {
            return false;
        }
        if (marker.getHoldingId() != null && target.getHoldingId() != null
                && !marker.getHoldingId().equals(target.getHoldingId())) {
            return false;
        }
        return classifications.get(candidateIndex).isTrade();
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

    /**
     * 一条流水的结构化分类与当前是否仍为有效交易
     */
    public record ResolvedChange(HoldingChange change, Classification classification,
                                 boolean effective, boolean needsReview) {

        /**
         * 是否为有效交易
         *
         * @return 未被撤销的真实交易返回 true
         */
        public boolean isEffectiveTrade() {
            return effective && classification.isTrade() && !needsReview;
        }
    }
}
