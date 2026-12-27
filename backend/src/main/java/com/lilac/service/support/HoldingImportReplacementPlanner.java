package com.lilac.service.support;

import com.lilac.config.FundClock;
import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.Holding;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.holding.HoldingTradeCalculator;
import com.lilac.domain.ledger.HoldingChangeClassifier;
import com.lilac.domain.ledger.HoldingLedgerReplayer;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingRecordType;
import com.lilac.enums.HoldingSourceType;
import com.lilac.enums.HoldingStatus;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.exception.BusinessException;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.HoldingMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.utils.ThrowUtils;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 账单替换的回放规划器，按最终完整流水模拟校验后再在同一事务内写入并重建
 */
@Slf4j
@Component
public class HoldingImportReplacementPlanner {

    private static final int MAX_VARIETIES = 30;
    private static final int NOTE_MAX_LENGTH = 255;
    private static final BigDecimal SHORTFALL_TOLERANCE = new BigDecimal("0.03");
    private static final BigDecimal ROUNDING_GAP_SHARES = new BigDecimal("0.5");
    private static final BigDecimal ROUNDING_GAP_RATIO = new BigDecimal("0.01");

    @Resource
    private HoldingChangeMapper holdingChangeMapper;

    @Resource
    private HoldingMapper holdingMapper;

    @Resource
    private VarietyMapper varietyMapper;

    @Resource
    private HoldingTradeCalculator tradeCalculator;

    @Resource
    private HoldingLedgerReplayer ledgerReplayer;

    @Resource
    private HoldingChangeClassifier changeClassifier;

    @Resource
    private FundClock fundClock;

    /**
     * 准备某品种的替换回放：解析全部新流水入账值，模拟最终事件集并校验替换影响
     */
    public VarietyPlan prepare(String varietyKey, List<HoldingImportRow> rows,
                               List<HoldingImportManualPurger.Replacement> replacements) {
        List<HoldingChange> allChanges = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, varietyKey));
        List<HoldingChangeClassifier.ResolvedChange> resolved = changeClassifier.resolve(allChanges);
        ThrowUtils.throwIf(resolved.stream().anyMatch(item -> item.needsReview()
                        && item.classification().recordType() == HoldingRecordType.REVOCATION),
                HttpsCodeEnum.PARAMS_ERROR, "该品种存在待复核撤销关联，已保留原账本");
        for (HoldingImportManualPurger.Replacement replacement : replacements) {
            boolean effective = resolved.stream().anyMatch(item -> item.isEffectiveTrade()
                    && Objects.equals(item.change().getId(), replacement.change().getId()));
            ThrowUtils.throwIf(!effective, HttpsCodeEnum.PARAMS_ERROR,
                    "所选手工流水已变化或不在可替换范围，请重新预览");
        }
        List<HoldingLedgerReplayer.Event> beforeEvents = ledgerReplayer.events(varietyKey);
        HoldingLedgerReplayer.Outcome before = ledgerReplayer.replay(beforeEvents);
        ThrowUtils.throwIf(before.conflict() != null || !ledgerReplayer.matchesHoldings(before, holdingsOf(varietyKey)),
                HttpsCodeEnum.PARAMS_ERROR, "原账本回放与当前份额不一致，已暂停手工流水替换");
        Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, varietyKey));
        checkHoldLimit(varietyKey, rows);
        List<Entry> entries = new ArrayList<>();
        IdentityHashMap<HoldingImportRow, Entry> byRow = new IdentityHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            Entry entry = resolveRow(varietyKey, variety, rows.get(i), i);
            entries.add(entry);
            byRow.put(rows.get(i), entry);
        }
        for (HoldingImportManualPurger.Replacement replacement : replacements) {
            for (HoldingImportRow row : replacement.rows()) {
                ThrowUtils.throwIf(!byRow.containsKey(row), HttpsCodeEnum.PARAMS_ERROR,
                        "所选账单已不在本次导入范围内，请重新预览");
            }
        }
        Map<Long, HoldingLedgerReplayer.Event> beforeById = beforeEvents.stream()
                .filter(event -> event.changeId() != null)
                .collect(Collectors.toMap(HoldingLedgerReplayer.Event::changeId, Function.identity(),
                        (left, right) -> left));
        for (HoldingImportManualPurger.Replacement replacement : replacements) {
            List<Entry> chosenEntries = replacement.rows().stream().map(byRow::get)
                    .filter(Objects::nonNull).toList();
            preserveEquivalentBatch(replacement, chosenEntries, beforeById);
        }
        Set<Long> removedIds = replacements.stream().map(item -> item.change().getId())
                .collect(Collectors.toSet());
        List<HoldingLedgerReplayer.Event> finalEvents = new ArrayList<>();
        for (HoldingLedgerReplayer.Event event : beforeEvents) {
            if (!removedIds.contains(event.changeId())) {
                finalEvents.add(event);
            }
        }
        for (Entry entry : entries) {
            finalEvents.add(entry.toEvent());
        }
        finalEvents.sort(HoldingLedgerReplayer.eventOrder());
        Map<Long, Entry> entryById = entries.stream()
                .collect(Collectors.toMap(Entry::changeId, Function.identity(), (left, right) -> left));
        List<HoldingLedgerReplayer.Event> resolvedEvents = new ArrayList<>(finalEvents.size());
        for (HoldingLedgerReplayer.Event event : finalEvents) {
            Entry entry = entryById.get(event.changeId());
            if (entry != null && !event.buy()) {
                HoldingLedgerReplayer.Outcome prefix = ledgerReplayer.replay(resolvedEvents);
                ThrowUtils.throwIf(prefix.conflict() != null, HttpsCodeEnum.PARAMS_ERROR,
                        "替换后完整回放出现日期或份额冲突：" + prefix.conflict());
                BigDecimal available = sumRemaining(prefix);
                BigDecimal sellable = prefix.batches().stream()
                        .filter(batch -> batch.openDate() == null
                                || !batch.openDate().isAfter(entry.openDate()))
                        .map(HoldingLedgerReplayer.Batch::remaining)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                entry.setShares(adjustSellShares(entry.shares(), available, sellable));
                event = new HoldingLedgerReplayer.Event(event.date(), event.changeId(), false,
                        entry.shares(), event.unitPrice(), event.batchKey(), event.tradeNo(), event.orderKey());
            }
            resolvedEvents.add(event);
        }
        HoldingLedgerReplayer.Outcome after = ledgerReplayer.replay(resolvedEvents);
        ThrowUtils.throwIf(after.conflict() != null, HttpsCodeEnum.PARAMS_ERROR,
                "替换后完整回放出现日期或份额冲突：" + after.conflict());
        VarietyPlan plan = new VarietyPlan(varietyKey, entries, replacements, beforeEvents, before);
        validate(plan, after);
        return plan;
    }

    /**
     * 在事务内写入新流水、退役原手工流水、回放重建并核对
     */
    public Applied apply(VarietyPlan plan) {
        String key = plan.varietyKey();
        for (Entry entry : plan.entries()) {
            HoldingChange change = new HoldingChange();
            change.setVarietyKey(key);
            change.setChangeType(entry.changeType());
            change.setShares(entry.shares());
            change.setUnitPrice(entry.unitPrice());
            change.setOpenDate(entry.openDate());
            change.setNote(clipNote(entry.note()));
            change.setHoldingId(entry.preserveHoldingId());
            change.setReplayOrder(entry.preserveOrderKey());
            change.setTradeNo(entry.tradeNo());
            change.setRecordType(HoldingRecordType.TRADE);
            change.setSourceType(entry.tradeNo() == null ? HoldingSourceType.MANUAL : HoldingSourceType.ALIPAY_IMPORT);
            holdingChangeMapper.insertSelective(change);
            entry.setChangeId(change.getId());
        }
        List<Long> removedIds = new ArrayList<>();
        for (HoldingImportManualPurger.Replacement replacement : plan.replacements()) {
            Long id = replacement.change().getId();
            ThrowUtils.throwIf(holdingChangeMapper.deleteById(id) != 1, HttpsCodeEnum.OPERATION_ERROR,
                    "原手工流水已变化，已撤回替换");
            removedIds.add(id);
        }
        HoldingLedgerReplayer.Outcome actual = ledgerReplayer.replay(ledgerReplayer.events(key));
        ThrowUtils.throwIf(actual.conflict() != null, HttpsCodeEnum.PARAMS_ERROR,
                "替换后完整回放出现日期或份额冲突：" + actual.conflict());
        validate(plan, actual);
        ledgerReplayer.rebuild(key, actual);
        ThrowUtils.throwIf(!ledgerReplayer.matchesHoldings(
                        ledgerReplayer.replay(ledgerReplayer.events(key)), holdingsOf(key)),
                HttpsCodeEnum.OPERATION_ERROR, "替换后账本对账不一致，已撤回替换");
        List<AppliedEntry> applied = new ArrayList<>();
        for (Entry entry : plan.entries()) {
            HoldingChange saved = holdingChangeMapper.selectOneById(entry.changeId());
            ThrowUtils.throwIf(saved == null, HttpsCodeEnum.OPERATION_ERROR, "替换写入的新流水丢失，已撤回替换");
            if (entry.changeType() == HoldingChangeType.SELL) {
                String note = clipNote(mergeNote(sellNote(entry.note()),
                        ledgerReplayer.deductDetail(key, entry.shares(), entry.openDate())));
                if (!Objects.equals(note, saved.getNote())) {
                    saved.setNote(note);
                    holdingChangeMapper.update(saved);
                }
            }
            List<Long> replacedIds = plan.replacements().stream()
                    .filter(replacement -> replacement.rows().stream().anyMatch(row -> row == entry.row()))
                    .map(replacement -> replacement.change().getId()).toList();
            applied.add(new AppliedEntry(entry.row(), saved.getId(), saved.getHoldingId(), saved.getShares(),
                    saved.getUnitPrice(), replacedIds));
        }
        BigDecimal beforeTotal = sumRemaining(plan.beforeOutcome());
        BigDecimal afterTotal = sumRemaining(actual);
        log.info("账单替换已回放 varietyKey={} 新流水={} 退役原流水={} 份额 {} -> {} 批次={}", key,
                applied.stream().map(item -> item.changeId() + "@" + item.holdingId()).toList(), removedIds,
                plain(beforeTotal), plain(afterTotal),
                applied.stream().map(item -> String.valueOf(item.holdingId())).toList());
        return new Applied(key, applied, removedIds, beforeTotal, afterTotal);
    }

    /**
     * 校验替换前后的批次、历史卖出与预计份额差，发现意外变化即拒绝整组
     */
    private void validate(VarietyPlan plan, HoldingLedgerReplayer.Outcome after) {
        HoldingLedgerReplayer.Outcome before = plan.beforeOutcome();
        Set<Long> removedIds = plan.replacements().stream().map(item -> item.change().getId())
                .collect(Collectors.toSet());
        Map<Long, HoldingLedgerReplayer.Batch> beforeBatches = before.batches().stream()
                .collect(Collectors.toMap(HoldingLedgerReplayer.Batch::changeId, Function.identity(),
                        (left, right) -> left));
        Map<Long, HoldingLedgerReplayer.Batch> afterBatches = after.batches().stream()
                .collect(Collectors.toMap(HoldingLedgerReplayer.Batch::changeId, Function.identity(),
                        (left, right) -> left));
        Map<Long, HoldingLedgerReplayer.Step> beforeSteps = before.steps().stream()
                .collect(Collectors.toMap(HoldingLedgerReplayer.Step::changeId, Function.identity(),
                        (left, right) -> left));
        Map<Long, HoldingLedgerReplayer.Step> afterSteps = after.steps().stream()
                .collect(Collectors.toMap(HoldingLedgerReplayer.Step::changeId, Function.identity(),
                        (left, right) -> left));
        for (HoldingLedgerReplayer.Event event : plan.beforeEvents()) {
            if (removedIds.contains(event.changeId())) {
                continue;
            }
            if (event.buy()) {
                HoldingLedgerReplayer.Batch old = beforeBatches.get(event.changeId());
                HoldingLedgerReplayer.Batch now = afterBatches.get(event.changeId());
                ThrowUtils.throwIf(old == null || now == null
                                || !sameNumber(old.remaining(), now.remaining())
                                || !sameNumber(old.costPrice(), now.costPrice())
                                || !Objects.equals(old.openDate(), now.openDate()),
                        HttpsCodeEnum.PARAMS_ERROR,
                        "替换会改变其他持仓批次的份额、日期或成本归属，已拒绝该基金组");
            } else {
                HoldingLedgerReplayer.Step old = beforeSteps.get(event.changeId());
                HoldingLedgerReplayer.Step now = afterSteps.get(event.changeId());
                ThrowUtils.throwIf(old == null || now == null
                                || !sameNumber(old.beforeShares(), now.beforeShares())
                                || !sameNumber(old.afterShares(), now.afterShares())
                                || !sameNumber(old.consumedCost(), now.consumedCost()),
                        HttpsCodeEnum.PARAMS_ERROR, "替换会改变历史卖出的份额或成本归属，已拒绝该基金组");
            }
        }
        IdentityHashMap<HoldingImportRow, Entry> entryByRow = new IdentityHashMap<>();
        for (Entry entry : plan.entries()) {
            entryByRow.put(entry.row(), entry);
        }
        for (HoldingImportManualPurger.Replacement replacement : plan.replacements()) {
            HoldingChange change = replacement.change();
            List<Entry> chosenEntries = replacement.rows().stream().map(entryByRow::get)
                    .filter(Objects::nonNull).toList();
            ThrowUtils.throwIf(chosenEntries.size() != replacement.rows().size(),
                    HttpsCodeEnum.PARAMS_ERROR, "所选账单已不在本次导入范围内，请重新预览");
            for (Entry entry : chosenEntries) {
                ThrowUtils.throwIf(entry.row().getTradeDate() == null
                                || !entry.row().getTradeDate().equals(entry.openDate()),
                        HttpsCodeEnum.PARAMS_ERROR, "账单实际成交日期与确认日期不一致，请重新预览");
            }
            boolean sameShares = chosenEntries.stream().map(Entry::shares)
                    .reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(change.getShares()) == 0;
            BigDecimal manualAmount = change.getShares().multiply(change.getUnitPrice())
                    .setScale(2, RoundingMode.HALF_UP);
            boolean sameAmount = amountMatches(chosenEntries, manualAmount);
            ThrowUtils.throwIf(!sameShares && !sameAmount, HttpsCodeEnum.PARAMS_ERROR,
                    "账单换算后的份额或金额与确认替换的手工流水不一致，请重新预览");
            if (change.getChangeType() == HoldingChangeType.BUY) {
                validateBuyReplacement(plan, change, chosenEntries, beforeBatches, afterBatches, removedIds);
            } else {
                validateSellReplacement(change, chosenEntries, beforeSteps, afterSteps);
            }
        }
        BigDecimal delta = BigDecimal.ZERO;
        for (HoldingImportManualPurger.Replacement replacement : plan.replacements()) {
            BigDecimal shares = replacement.change().getShares() == null
                    ? BigDecimal.ZERO : replacement.change().getShares();
            delta = replacement.change().getChangeType() == HoldingChangeType.BUY
                    ? delta.subtract(shares) : delta.add(shares);
        }
        for (Entry entry : plan.entries()) {
            delta = entry.changeType() == HoldingChangeType.BUY ? delta.add(entry.shares()) : delta.subtract(entry.shares());
        }
        BigDecimal beforeTotal = sumRemaining(before);
        BigDecimal afterTotal = sumRemaining(after);
        ThrowUtils.throwIf(afterTotal.compareTo(beforeTotal.add(delta)) != 0, HttpsCodeEnum.PARAMS_ERROR,
                "替换后预计份额与当前差额不一致，已拒绝该基金组");
    }

    /**
     * 核对换算后的实际金额仍与已确认的手工流水同额，允许份额折算的分位舍入误差
     */
    private boolean amountMatches(List<Entry> chosenEntries, BigDecimal manualAmount) {
        if (chosenEntries.stream().anyMatch(entry -> entry.unitPrice() == null)) {
            return false;
        }
        BigDecimal derived = chosenEntries.stream()
                .map(entry -> entry.shares().multiply(entry.unitPrice()).setScale(2, RoundingMode.HALF_UP))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (derived.compareTo(manualAmount) == 0) {
            return true;
        }
        if (chosenEntries.stream().anyMatch(entry -> entry.row().getAmount() == null)) {
            return false;
        }
        BigDecimal stated = chosenEntries.stream()
                .map(entry -> entry.row().getAmount().setScale(2, RoundingMode.HALF_UP))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (stated.compareTo(manualAmount) != 0) {
            return false;
        }
        for (Entry entry : chosenEntries) {
            BigDecimal statedAmount = entry.row().getAmount().setScale(2, RoundingMode.HALF_UP);
            BigDecimal derivedAmount = entry.shares().multiply(entry.unitPrice()).setScale(2, RoundingMode.HALF_UP);
            BigDecimal tolerance = entry.unitPrice().multiply(new BigDecimal("0.005"))
                    .add(new BigDecimal("0.005")).max(new BigDecimal("0.01")).setScale(2, RoundingMode.HALF_UP);
            if (derivedAmount.subtract(statedAmount).abs().compareTo(tolerance) > 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 校验买入替换：等价一对一沿用原批次，其他替换不得留下对原批次的引用
     */
    private void validateBuyReplacement(VarietyPlan plan, HoldingChange change, List<Entry> chosenEntries,
                                        Map<Long, HoldingLedgerReplayer.Batch> beforeBatches,
                                        Map<Long, HoldingLedgerReplayer.Batch> afterBatches,
                                        Set<Long> removedIds) {
        HoldingLedgerReplayer.Batch oldBatch = beforeBatches.get(change.getId());
        if (oldBatch == null || oldBatch.batchKey() == null) {
            return;
        }
        Long oldHoldingId = oldBatch.batchKey();
        Entry only = chosenEntries.size() == 1 ? chosenEntries.get(0) : null;
        if (equivalentBuy(change, only)) {
            ThrowUtils.throwIf(!oldHoldingId.equals(only.preserveHoldingId()), HttpsCodeEnum.PARAMS_ERROR,
                    "替换后原持仓批次未能接续，已拒绝该基金组");
            HoldingLedgerReplayer.Batch newBatch = afterBatches.get(only.changeId());
            ThrowUtils.throwIf(newBatch == null, HttpsCodeEnum.PARAMS_ERROR,
                    "替换后原持仓批次未能接续，已拒绝该基金组");
            return;
        }
        List<HoldingChange> references = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, plan.varietyKey())
                .eq(HoldingChange::getHoldingId, oldHoldingId));
        ThrowUtils.throwIf(references.stream().anyMatch(other -> !removedIds.contains(other.getId())
                        && !Objects.equals(other.getId(), change.getId())),
                HttpsCodeEnum.PARAMS_ERROR, "替换会改变已有流水关联的持仓批次，已拒绝该基金组");
    }

    /**
     * 为等价一对一的买入替换预先确定沿用的原持仓批次，供模拟与实际回放使用同一排序键
     */
    private void preserveEquivalentBatch(HoldingImportManualPurger.Replacement replacement,
                                         List<Entry> chosenEntries,
                                         Map<Long, HoldingLedgerReplayer.Event> beforeById) {
        HoldingChange change = replacement.change();
        if (change.getChangeType() != HoldingChangeType.BUY || chosenEntries.size() != 1) {
            return;
        }
        Entry only = chosenEntries.get(0);
        HoldingLedgerReplayer.Event old = beforeById.get(change.getId());
        if (old != null && old.batchKey() != null && equivalentBuy(change, only)) {
            only.setPreserveHoldingId(old.batchKey());
            // 批次主键可能是后补的，原买入实际使用的排序键要一并沿用
            only.setPreserveOrderKey(HoldingLedgerReplayer.effectiveOrderKey(old));
        }
    }

    /**
     * 判断一对一买入替换是否与手工流水同份额、同业务日、同成本价
     */
    private boolean equivalentBuy(HoldingChange change, Entry only) {
        return only != null && only.changeType() == HoldingChangeType.BUY
                && only.shares().compareTo(change.getShares()) == 0
                && Objects.equals(only.openDate(), change.getOpenDate())
                && sameNumber(only.unitPrice(), change.getUnitPrice());
    }

    /**
     * 校验卖出替换：等价的一对一替换必须保持卖出的份额与成本归属
     */
    private void validateSellReplacement(HoldingChange change, List<Entry> chosenEntries,
                                         Map<Long, HoldingLedgerReplayer.Step> beforeSteps,
                                         Map<Long, HoldingLedgerReplayer.Step> afterSteps) {
        if (chosenEntries.size() != 1) {
            return;
        }
        Entry only = chosenEntries.get(0);
        if (only.changeType() != HoldingChangeType.SELL
                || only.shares().compareTo(change.getShares()) != 0
                || !Objects.equals(only.openDate(), change.getOpenDate())) {
            return;
        }
        HoldingLedgerReplayer.Step old = beforeSteps.get(change.getId());
        HoldingLedgerReplayer.Step now = afterSteps.get(only.changeId());
        ThrowUtils.throwIf(old == null || now == null
                        || !sameNumber(old.beforeShares(), now.beforeShares())
                        || !sameNumber(old.afterShares(), now.afterShares())
                        || !sameNumber(old.consumedCost(), now.consumedCost()),
                HttpsCodeEnum.PARAMS_ERROR, "替换会改变卖出成本归属，已拒绝该基金组");
    }

    /**
     * 按买卖入账规则把一行请求解析成应落库的流水值
     */
    private Entry resolveRow(String varietyKey, Variety variety, HoldingImportRow row, int order) {
        String action = row.getAction() == null ? "" : row.getAction().toUpperCase();
        return switch (action) {
            case "BUY", "CONVERT_IN" -> resolveBuy(varietyKey, variety, row, order);
            case "SELL", "CONVERT" -> resolveSell(varietyKey, row, "CONVERT".equals(action), order);
            default -> throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR, "不支持的动作：" + row.getAction());
        };
    }

    /**
     * 解析买入与转换转入的份额、成本价与实际业务日
     */
    private Entry resolveBuy(String varietyKey, Variety variety, HoldingImportRow row, int order) {
        ThrowUtils.throwIf(variety == null, HttpsCodeEnum.PARAMS_ERROR,
                "品种 " + varietyKey + " 尚未注册，请先通过代码消歧确认身份");
        ThrowUtils.throwIf(!Boolean.TRUE.equals(variety.getConfirmed()), HttpsCodeEnum.PARAMS_ERROR,
                "品种 " + varietyKey + " 类型待确认，请先指定类型再录入持仓");
        ThrowUtils.throwIf(row.getShares() != null && row.getShares().signum() <= 0,
                HttpsCodeEnum.PARAMS_ERROR, "份额必须为正数");
        ThrowUtils.throwIf((row.getShares() == null || row.getShares().signum() <= 0)
                        && (row.getAmount() == null || row.getAmount().signum() <= 0),
                HttpsCodeEnum.PARAMS_ERROR, "买入份额或买入金额必须填一个，且为正数");
        ThrowUtils.throwIf(row.getAmount() != null && row.getAmount().signum() < 0,
                HttpsCodeEnum.PARAMS_ERROR, "买入金额不能为负数");
        ThrowUtils.throwIf(row.getUnitPrice() != null && row.getUnitPrice().signum() <= 0,
                HttpsCodeEnum.PARAMS_ERROR, "成本价必须为正数，为 0 无法计算盈亏");
        HoldingBuyRequest request = new HoldingBuyRequest();
        request.setVarietyKey(varietyKey);
        request.setOpenDate(row.getTradeDate());
        request.setTradeNo(row.getTradeNo());
        request.setNote(row.getNote());
        if (row.getShares() != null && row.getShares().signum() > 0) {
            request.setShares(row.getShares());
            request.setCostPrice(row.getUnitPrice());
        } else {
            request.setAmount(row.getAmount());
        }
        LocalDate openDate = row.getTradeDate() == null ? fundClock.today() : row.getTradeDate();
        HoldingTradeCalculator.BuyFigure figure = tradeCalculator.resolveBuyFigure(variety, request, openDate);
        ThrowUtils.throwIf(figure == null, HttpsCodeEnum.PARAMS_ERROR,
                tradeCalculator.noNetWorthReason(variety, openDate));
        LocalDate actualDate = figure.openDate() == null ? openDate : figure.openDate();
        String note = row.getNote() == null || row.getNote().isBlank() ? null : row.getNote().strip();
        return new Entry(row, HoldingChangeType.BUY, figure.shares(), figure.costPrice(), actualDate, note,
                cleanTradeNo(row.getTradeNo()), order);
    }

    /**
     * 解析卖出与转换转出的份额、成交净值与业务日
     */
    private Entry resolveSell(String varietyKey, HoldingImportRow row, boolean convert, int order) {
        HoldingSellRequest request = new HoldingSellRequest();
        request.setVarietyKey(varietyKey);
        request.setTradeDate(row.getTradeDate());
        request.setTradeNo(row.getTradeNo());
        request.setNote(row.getNote());
        request.setTolerateShortfall(Boolean.TRUE);
        if (row.getShares() != null && row.getShares().signum() > 0) {
            request.setShares(row.getShares());
            request.setUnitPrice(row.getUnitPrice());
        } else if (convert) {
            BigDecimal outgoing = row.getTransferOutAmount() != null
                    && row.getTransferOutAmount().signum() > 0 ? row.getTransferOutAmount() : row.getAmount();
            request.setAmount(outgoing);
        } else {
            request.setAmount(row.getAmount());
        }
        BigDecimal shares = tradeCalculator.resolveSellShares(request, varietyKey);
        ThrowUtils.throwIf(shares == null || shares.signum() <= 0, HttpsCodeEnum.PARAMS_ERROR,
                "卖出份额必须为正数");
        LocalDate tradeDate = request.getTradeDate() == null ? fundClock.today() : request.getTradeDate();
        ThrowUtils.throwIf(tradeDate.isAfter(fundClock.today()), HttpsCodeEnum.PARAMS_ERROR,
                "卖出日期不能晚于今天");
        BigDecimal unitPrice = request.getUnitPrice() != null && request.getUnitPrice().signum() > 0
                ? request.getUnitPrice() : null;
        String note = row.getNote();
        if (convert && note == null) {
            note = "转换转出";
        }
        return new Entry(row, HoldingChangeType.SELL, shares, unitPrice, tradeDate, note,
                cleanTradeNo(row.getTradeNo()), order);
    }

    /**
     * 校验本次新买入不会超过持有品种数量上限
     */
    private void checkHoldLimit(String varietyKey, List<HoldingImportRow> rows) {
        List<Holding> allHolding = holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getStatus, HoldingStatus.HOLDING));
        Set<String> heldKeys = allHolding.stream().map(Holding::getVarietyKey).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (heldKeys.contains(varietyKey)) {
            return;
        }
        boolean willBuy = rows.stream().anyMatch(row -> {
            String action = row.getAction() == null ? "" : row.getAction().toUpperCase();
            return "BUY".equals(action) || "CONVERT_IN".equals(action);
        });
        if (willBuy) {
            ThrowUtils.throwIf(heldKeys.size() >= MAX_VARIETIES, HttpsCodeEnum.PARAMS_ERROR,
                    "持仓已达 " + MAX_VARIETIES + " 只上限，请先清仓或分批处理");
        }
    }

    /**
     * 复刻卖出入账时的清仓与小幅超出调整，份额以完整事件集模拟出的状态为准
     */
    private BigDecimal adjustSellShares(BigDecimal shares, BigDecimal available, BigDecimal sellable) {
        BigDecimal adjusted = shares;
        boolean clearAll = withinRoundingGap(shares, available);
        if (clearAll) {
            adjusted = available;
        } else if (shares.compareTo(sellable) > 0 && sellable.signum() > 0) {
            BigDecimal gap = shares.subtract(sellable);
            if (gap.divide(sellable, 6, RoundingMode.HALF_UP).compareTo(SHORTFALL_TOLERANCE) <= 0) {
                adjusted = sellable;
            }
        }
        ThrowUtils.throwIf(!clearAll && adjusted.compareTo(available) > 0, HttpsCodeEnum.PARAMS_ERROR,
                "卖出份额超过当前持有 " + plain(available) + " 份");
        ThrowUtils.throwIf(adjusted.signum() <= 0, HttpsCodeEnum.PARAMS_ERROR,
                "替换后按日期回放出现份额冲突，请核对账单日期或份额");
        return adjusted;
    }

    /**
     * 判断卖出量与持有量是否只差舍入零头
     */
    private boolean withinRoundingGap(BigDecimal shares, BigDecimal available) {
        if (shares == null || available == null || available.signum() <= 0
                || shares.compareTo(available) > 0) {
            return false;
        }
        BigDecimal gap = available.subtract(shares);
        BigDecimal ratio = gap.divide(available, 6, RoundingMode.HALF_UP);
        return gap.compareTo(ROUNDING_GAP_SHARES) <= 0 && ratio.compareTo(ROUNDING_GAP_RATIO) <= 0;
    }

    /**
     * 取合计剩余份额
     */
    private BigDecimal sumRemaining(HoldingLedgerReplayer.Outcome outcome) {
        return outcome.batches().stream().map(HoldingLedgerReplayer.Batch::remaining)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * 取某品种全部未删除的持仓批次
     */
    private List<Holding> holdingsOf(String varietyKey) {
        return holdingMapper.selectListByQuery(QueryWrapper.create().eq(Holding::getVarietyKey, varietyKey));
    }

    /**
     * 判断两个数值是否相等，空值按同空处理
     */
    private boolean sameNumber(BigDecimal left, BigDecimal right) {
        if (left == null || right == null) {
            return left == null && right == null;
        }
        return left.compareTo(right) == 0;
    }

    /**
     * 抄写卖出备注：先写来由再写先进先出口径
     */
    private String sellNote(String note) {
        return note == null || note.isBlank() ? "按先进先出扣减" : note.strip() + "；按先进先出扣减";
    }

    /**
     * 把补充说明接在已有备注后面，已有备注以它结尾时不重复追加
     */
    private String mergeNote(String note, String extra) {
        if (extra == null || extra.isBlank()) {
            return note;
        }
        return note == null || note.isBlank() ? extra : note + "；" + extra;
    }

    /**
     * 截断备注到列宽以内
     */
    private String clipNote(String note) {
        if (note == null || note.length() <= NOTE_MAX_LENGTH) {
            return note;
        }
        return note.substring(0, NOTE_MAX_LENGTH - 1) + "…";
    }

    /**
     * 交易号去空白，空值转成 null
     */
    private String cleanTradeNo(String tradeNo) {
        return tradeNo == null || tradeNo.isBlank() ? null : tradeNo.strip();
    }

    /**
     * 数值转纯文本
     */
    private String plain(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    /**
     * 已按入账规则解析好的一条新流水
     */
    public static final class Entry {

        private final HoldingImportRow row;
        private final HoldingChangeType changeType;
        private final BigDecimal unitPrice;
        private final LocalDate openDate;
        private final String note;
        private final String tradeNo;
        private BigDecimal shares;
        private Long changeId;
        private Long preserveHoldingId;
        private Long preserveOrderKey;

        /**
         * 建一条规划中的新流水
         *
         * @param row        原始请求行
         * @param changeType 入账方向，只取 BUY 或 SELL
         * @param shares     实际入账份额
         * @param unitPrice  成交价或成本价，可为空
         * @param openDate   实际业务日
         * @param note       流水备注
         * @param tradeNo    清理后的交易号
         * @param order      组内顺序
         */
        Entry(HoldingImportRow row, HoldingChangeType changeType, BigDecimal shares, BigDecimal unitPrice,
              LocalDate openDate, String note, String tradeNo, int order) {
            this.row = row;
            this.changeType = changeType;
            this.shares = shares;
            this.unitPrice = unitPrice;
            this.openDate = openDate;
            this.note = note;
            this.tradeNo = tradeNo;
            // 规划期占位主键，保持在真实雪花主键之后且按入组顺序递增
            this.changeId = Long.MAX_VALUE - 1_000_000L + order;
        }

        /**
         * 转成回放事件
         */
        HoldingLedgerReplayer.Event toEvent() {
            return new HoldingLedgerReplayer.Event(openDate, changeId, changeType == HoldingChangeType.BUY,
                    shares, unitPrice, preserveHoldingId, tradeNo, preserveOrderKey);
        }

        /**
         * 取原始请求行
         */
        public HoldingImportRow row() {
            return row;
        }

        /**
         * 取入账方向
         */
        public HoldingChangeType changeType() {
            return changeType;
        }

        /**
         * 取实际入账份额
         */
        public BigDecimal shares() {
            return shares;
        }

        /**
         * 调整实际入账份额
         */
        void setShares(BigDecimal shares) {
            this.shares = shares;
        }

        /**
         * 取成交价或成本价
         */
        public BigDecimal unitPrice() {
            return unitPrice;
        }

        /**
         * 取实际业务日
         */
        public LocalDate openDate() {
            return openDate;
        }

        /**
         * 取流水备注
         */
        String note() {
            return note;
        }

        /**
         * 取清理后的交易号
         */
        String tradeNo() {
            return tradeNo;
        }

        /**
         * 取规划或落库后的流水主键
         */
        Long changeId() {
            return changeId;
        }

        /**
         * 替换成落库后的真实主键
         */
        void setChangeId(Long changeId) {
            this.changeId = changeId;
        }

        /**
         * 取要沿用的原持仓批次主键
         */
        Long preserveHoldingId() {
            return preserveHoldingId;
        }

        /**
         * 记录等价替换要沿用的原持仓批次主键
         */
        void setPreserveHoldingId(Long preserveHoldingId) {
            this.preserveHoldingId = preserveHoldingId;
        }

        /**
         * 取要沿用的原回放排序键
         */
        Long preserveOrderKey() {
            return preserveOrderKey;
        }

        /**
         * 记录等价替换要沿用的原回放排序键
         */
        void setPreserveOrderKey(Long preserveOrderKey) {
            this.preserveOrderKey = preserveOrderKey;
        }
    }

    /**
     * 某品种一次替换的完整回放计划
     */
    public static final class VarietyPlan {

        private final String varietyKey;
        private final List<Entry> entries;
        private final List<HoldingImportManualPurger.Replacement> replacements;
        private final List<HoldingLedgerReplayer.Event> beforeEvents;
        private final HoldingLedgerReplayer.Outcome beforeOutcome;

        /**
         * 建一份品种回放计划
         */
        VarietyPlan(String varietyKey, List<Entry> entries,
                    List<HoldingImportManualPurger.Replacement> replacements,
                    List<HoldingLedgerReplayer.Event> beforeEvents,
                    HoldingLedgerReplayer.Outcome beforeOutcome) {
            this.varietyKey = varietyKey;
            this.entries = entries;
            this.replacements = replacements;
            this.beforeEvents = beforeEvents;
            this.beforeOutcome = beforeOutcome;
        }

        /**
         * 取品种业务主键
         */
        public String varietyKey() {
            return varietyKey;
        }

        /**
         * 取解析好的新流水
         */
        public List<Entry> entries() {
            return entries;
        }

        /**
         * 取已确认替换的手工流水
         */
        public List<HoldingImportManualPurger.Replacement> replacements() {
            return replacements;
        }

        /**
         * 取替换前的有效事件
         */
        public List<HoldingLedgerReplayer.Event> beforeEvents() {
            return beforeEvents;
        }

        /**
         * 取替换前的回放结果
         */
        public HoldingLedgerReplayer.Outcome beforeOutcome() {
            return beforeOutcome;
        }
    }

    /**
     * 一条新流水落库后的回执信息
     */
    public record AppliedEntry(HoldingImportRow row, Long changeId, Long holdingId, BigDecimal shares,
                               BigDecimal unitPrice, List<Long> replacedChangeIds) {
    }

    /**
     * 某品种替换写入完成后的结果
     */
    public record Applied(String varietyKey, List<AppliedEntry> entries, List<Long> removedChangeIds,
                          BigDecimal beforeShares, BigDecimal afterShares) {
    }
}
