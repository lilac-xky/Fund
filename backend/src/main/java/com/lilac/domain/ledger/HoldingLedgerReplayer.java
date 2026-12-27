package com.lilac.domain.ledger;

import com.lilac.domain.entity.Holding;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingStatus;
import com.lilac.enums.HoldingRecordType;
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
import java.util.Comparator;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 持仓账本回放器，把变动历史按日期重放成持仓批次，供补录早前卖出后整只基金重算
 */
@Slf4j
@Component
public class HoldingLedgerReplayer {

    private static final int PRICE_SCALE = 4;

    @Resource
    private HoldingChangeMapper holdingChangeMapper;

    @Resource
    private HoldingMapper holdingMapper;

    @Resource
    private HoldingChangeClassifier classifier;

    @Resource
    private VarietyMapper varietyMapper;

    /**
     * 按品种键顺序加行锁，将同一品种的账本写入串行到事务提交
     */
    public void lockForMutation(Collection<String> varietyKeys) {
        varietyKeys.stream().distinct().sorted().forEach(key -> varietyMapper.selectOneByQuery(
                QueryWrapper.create().eq(Variety::getVarietyKey, key).forUpdate()));
    }

    /**
     * 待复核撤销保留原交易，并阻止当前品种的破坏性修改和回放重建
     */
    public void assertNoUnresolvedRevocation(String varietyKey) {
        List<HoldingChange> changes = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, varietyKey));
        ThrowUtils.throwIf(classifier.resolve(changes).stream().anyMatch(item -> item.needsReview()
                && item.classification().recordType() == HoldingRecordType.REVOCATION),
                HttpsCodeEnum.PARAMS_ERROR, "该品种存在待复核撤销关联，已保留原账本");
    }

    /**
     * 取某品种可用于回放的变动事件，按成交日与「同日先买后卖」排序
     *
     * @param varietyKey 品种业务主键
     * @return 事件列表，跳过了自动更正留痕与已撤销的买入
     */
    public List<Event> events(String varietyKey) {
        List<HoldingChange> changes = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, varietyKey));
        List<HoldingChangeClassifier.ResolvedChange> resolved = classifier.resolve(changes);
        // 老留痕的 openDate 早于该列上线，只能退回录入日，否则回放会产出无日期的批次
        Map<Long, LocalDate> holdingDates = holdingDatesOf(changes);
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < changes.size(); i++) {
            HoldingChange change = changes.get(i);
            if (!resolved.get(i).isEffectiveTrade()) {
                continue;
            }
            if (change.getShares() == null || change.getShares().signum() <= 0) {
                continue;
            }
            events.add(new Event(eventDateOf(change, holdingDates), change.getId(),
                    change.getChangeType() == HoldingChangeType.BUY,
                    change.getShares(), change.getUnitPrice(),
                    change.getHoldingId(), change.getTradeNo(), change.getReplayOrder()));
        }
        events.sort(eventOrder());
        return events;
    }

    /**
     * 回放事件的稳定顺序：业务日期、同日先买后卖、买入按批次键或流水主键、卖出按流水主键
     */
    public static Comparator<Event> eventOrder() {
        return Comparator
                .comparing((Event event) -> event.date() == null ? LocalDate.MAX : event.date())
                .thenComparing(event -> event.buy() ? 0 : 1)
                .thenComparing(HoldingLedgerReplayer::effectiveOrderKey);
    }

    /**
     * 取事件参与同日排序的稳定键：优先沿用回放排序键，否则买入取批次键与流水主键的较早者
     *
     * @param event 回放事件
     * @return 排序键
     */
    public static long effectiveOrderKey(Event event) {
        if (event.orderKey() != null) {
            return event.orderKey();
        }
        if (event.buy()) {
            Long batchKey = event.batchKey();
            Long changeId = event.changeId();
            if (batchKey != null && changeId != null) {
                return Math.min(batchKey, changeId);
            }
            if (batchKey != null) {
                return batchKey;
            }
            return changeId == null ? Long.MAX_VALUE : changeId;
        }
        return event.changeId() == null ? Long.MAX_VALUE : event.changeId();
    }

    /**
     * 取留痕里空着的业务日期：优先用对应批次上的建仓日，其次退回录入时间
     *
     * @param change       留痕
     * @param holdingDates 批次主键到建仓日
     * @return 业务日期，实在推不出时返回 null
     */
    private LocalDate eventDateOf(HoldingChange change, Map<Long, LocalDate> holdingDates) {
        if (change.getOpenDate() != null) {
            return change.getOpenDate();
        }
        LocalDate fromHolding = change.getHoldingId() == null ? null
                : holdingDates.get(change.getHoldingId());
        if (fromHolding != null) {
            return fromHolding;
        }
        // 录入时间不是真实成交日，但总比没有日期好：回放与插入都要求它非空
        LocalDate createDate = change.getCreateTime() == null ? null : change.getCreateTime().toLocalDate();
        if (createDate != null) {
            log.warn("变动留痕缺少业务日期，按录入日 {} 回放 id={} key={}", createDate, change.getId(),
                    change.getVarietyKey());
        }
        return createDate;
    }

    /**
     * 取留痕关联批次的建仓日，供补齐空着的业务日期
     *
     * @param changes 该品种全部留痕
     * @return 批次主键到建仓日
     */
    private Map<Long, LocalDate> holdingDatesOf(List<HoldingChange> changes) {
        Map<Long, LocalDate> dates = new LinkedHashMap<>();
        Set<Long> ids = new HashSet<>();
        for (HoldingChange change : changes) {
            if (change.getHoldingId() != null) {
                ids.add(change.getHoldingId());
            }
        }
        if (ids.isEmpty()) {
            return dates;
        }
        for (Holding holding : holdingMapper.selectListByQuery(QueryWrapper.create()
                .in(Holding::getId, ids))) {
            if (holding.getOpenDate() != null) {
                dates.put(holding.getId(), holding.getOpenDate());
            }
        }
        return dates;
    }

    /**
     * 按先进先出回放事件，返回每个事件之后的合计份额与消耗成本
     *
     * @param events 已排序事件
     * @return 回放结果，中途份额不足时带上冲突说明
     */
    public Outcome replay(List<Event> events) {
        List<Batch> batches = new ArrayList<>();
        List<Step> steps = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Event event : events) {
            if (event.buy()) {
                batches.add(new Batch(event.changeId(), event.batchKey(), event.date(),
                        event.unitPrice(), event.shares(), event.shares()));
                total = total.add(event.shares());
                steps.add(new Step(event.changeId(), event.date(), null, total, BigDecimal.ZERO));
                continue;
            }
            BigDecimal before = total;
            BigDecimal remaining = event.shares();
            BigDecimal cost = BigDecimal.ZERO;
            for (Batch batch : batches) {
                if (remaining.signum() <= 0) {
                    break;
                }
                if (batch.remaining().signum() <= 0) {
                    continue;
                }
                BigDecimal take = batch.remaining().min(remaining);
                if (batch.costPrice() != null) {
                    cost = cost.add(take.multiply(batch.costPrice()));
                }
                batch.setRemaining(batch.remaining().subtract(take));
                remaining = remaining.subtract(take);
            }
            if (remaining.signum() > 0) {
                return new Outcome(batches, steps, conflictOf(event, before, remaining));
            }
            total = total.subtract(event.shares());
            steps.add(new Step(event.changeId(), event.date(), before, total, cost));
        }
        return new Outcome(batches, steps, null);
    }

    /**
     * 拼一条份额不足的可读说明，写清是哪一笔、卡在多少份
     *
     * @param event   冲突事件
     * @param before  该事件发生前的合计份额
     * @param missing 还差多少份
     * @return 说明
     */
    private String conflictOf(Event event, BigDecimal before, BigDecimal missing) {
        return (event.buy() ? "买入" : "卖出") + " " + plain(event.shares()) + " 份（" + event.date()
                + "）时账上只有 " + plain(before) + " 份，还差 " + plain(missing) + " 份";
    }

    /**
     * 按回放结果重建某品种的持仓批次，尽量沿用原批次主键，只增删差集
     *
     * @param varietyKey 品种业务主键
     * @param outcome    回放结果
     */
    public void rebuild(String varietyKey, Outcome outcome) {
        assertNoUnresolvedRevocation(varietyKey);
        List<Holding> existing = new ArrayList<>(holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getVarietyKey, varietyKey)));
        Map<Long, Holding> idle = new LinkedHashMap<>();
        for (Holding holding : existing) {
            idle.put(holding.getId(), holding);
        }
        Map<Long, Long> rowIdByChange = new LinkedHashMap<>();
        for (Batch batch : outcome.batches()) {
            HoldingChange origin = holdingChangeMapper.selectOneById(batch.changeId());
            Long keepId = origin == null ? null : origin.getHoldingId();
            Holding row = keepId == null ? null : idle.remove(keepId);
            if (row == null) {
                row = new Holding();
            }
            row.setVarietyKey(varietyKey);
            row.setShares(batch.remaining());
            row.setCostPrice(batch.costPrice() == null ? BigDecimal.ZERO : batch.costPrice());
            // holding.openDate 是 NOT NULL 且无默认值，批次无日期会让插入直接失败
            row.setOpenDate(batch.openDate() == null ? LocalDate.now() : batch.openDate());
            row.setStatus(batch.remaining().signum() > 0 ? HoldingStatus.HOLDING : HoldingStatus.CLOSED);
            if (row.getId() == null) {
                holdingMapper.insertSelective(row);
            } else {
                holdingMapper.update(row);
            }
            rowIdByChange.put(batch.changeId(), row.getId());
        }
        // 回放后不再存在的批次逻辑删除，变动历史照旧保留可追溯
        for (Holding stale : idle.values()) {
            holdingMapper.deleteById(stale.getId());
        }
        // 买入留痕要指到批次，否则「改批次」「撤销批次」会定位不到
        for (Batch batch : outcome.batches()) {
            HoldingChange change = holdingChangeMapper.selectOneById(batch.changeId());
            if (change == null) {
                continue;
            }
            Long target = rowIdByChange.get(batch.changeId());
            if (Objects.equals(change.getHoldingId(), target)) {
                continue;
            }
            change.setHoldingId(target);
            holdingChangeMapper.update(change);
        }
        for (Step step : outcome.steps()) {
            HoldingChange change = holdingChangeMapper.selectOneById(step.changeId());
            if (change == null) {
                continue;
            }
            change.setAfterShares(step.afterShares());
            change.setBeforeShares(step.beforeShares());
            // 回放补齐的业务日期顺手落库，老留痕下次就不必再推一遍
            if (change.getOpenDate() == null && step.date() != null) {
                change.setOpenDate(step.date());
            }
            // 手工补录时没填净值，回放算出的加权成本才准
            if (!step.buy() && change.getUnitPrice() == null && change.getShares() != null
                    && change.getShares().signum() > 0) {
                change.setUnitPrice(step.consumedCost()
                        .divide(change.getShares(), PRICE_SCALE, RoundingMode.HALF_UP));
            }
            holdingChangeMapper.update(change);
        }
        log.info("持仓账本已回放重建 varietyKey={} 批次={} 事件={}", varietyKey,
                outcome.batches().size(), outcome.steps().size());
    }

    /**
     * 判断某品种在指定日期及之后是否已有卖出，补录早前的买入会改变它们的扣减归属
     *
     * @param varietyKey 品种业务主键
     * @param date       建仓日
     * @return 有后续卖出返回 true
     */
    public boolean hasSellOnOrAfter(String varietyKey, LocalDate date) {
        if (date == null) {
            return false;
        }
        List<HoldingChange> all = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, varietyKey));
        List<HoldingChangeClassifier.ResolvedChange> resolved = classifier.resolve(all);
        for (HoldingChangeClassifier.ResolvedChange item : resolved) {
            HoldingChange sell = item.change();
            if (!item.isEffectiveTrade() || sell.getChangeType() != HoldingChangeType.SELL) {
                continue;
            }
            if (sell.getOpenDate() == null || !sell.getOpenDate().isBefore(date)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 列出某笔卖出在回放里实际扣了哪几批，供留痕写明先进先出路径
     *
     * @param varietyKey 品种业务主键
     * @param sellShares 卖出份额
     * @param tradeDate  卖出日
     * @return 明细文本，拼不出来返回空串
     */
    public String deductDetail(String varietyKey, BigDecimal sellShares, LocalDate tradeDate) {
        if (sellShares == null || sellShares.signum() <= 0 || tradeDate == null) {
            return "";
        }
        // 只回放到这笔卖出之前，后面的卖出与本笔无关
        List<Event> prior = events(varietyKey).stream()
                .filter(event -> event.date() == null || event.date().isBefore(tradeDate))
                .toList();
        Outcome before = replay(prior);
        if (before.conflict() != null) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        BigDecimal left = sellShares;
        for (Batch batch : before.batches()) {
            if (left.signum() <= 0) {
                break;
            }
            BigDecimal take = batch.remaining().min(left);
            if (take.signum() <= 0) {
                continue;
            }
            parts.add(plain(take) + " 份（" + plain(batch.costPrice()) + " 元/份，买入 "
                    + batch.openDate() + "）");
            left = left.subtract(take);
        }
        return parts.isEmpty() ? "" : "扣减 " + String.join("、", parts);
    }

    /**
     * 核对回放结果与留存的每个批次及其份额、成本和日期
     */
    public boolean matchesHoldings(HoldingLedgerReplayer.Outcome outcome, List<Holding> holdings) {
        if (outcome.conflict() != null || outcome.batches().size() != holdings.size()) {
            return false;
        }
        Map<Long, Holding> byId = holdings.stream().collect(Collectors.toMap(Holding::getId, row -> row));
        for (HoldingLedgerReplayer.Batch batch : outcome.batches()) {
            Holding holding = byId.remove(batch.batchKey());
            if (holding == null || holding.getShares() == null
                    || batch.remaining().compareTo(holding.getShares()) != 0
                    || batch.costPrice() == null || holding.getCostPrice() == null
                    || batch.costPrice().compareTo(holding.getCostPrice()) != 0
                    || !Objects.equals(batch.openDate(), holding.getOpenDate())
                    || holding.getStatus() != (batch.remaining().signum() > 0 ? HoldingStatus.HOLDING : HoldingStatus.CLOSED)) {
                return false;
            }
        }
        return byId.isEmpty();
    }

    /**
     * 校验整只基金逐批与当前持仓一致后才允许删除原交易
     */
    public boolean fullyReconciles(String varietyKey) {
        List<Holding> holdings = holdingMapper.selectListByQuery(QueryWrapper.create()
                .eq(Holding::getVarietyKey, varietyKey));
        return matchesHoldings(replay(events(varietyKey)), holdings);
    }

    /**
     * 判断某品种的账本是否可信：回放无冲突，且回放合计与页面持仓合计一致
     *
     * <p>老数据的「改批次」只追加了说明留痕，原始买入没跟着改，回放会把改小的旧值算回来。</p>
     *
     * @param varietyKey 品种业务主键
     * @return 可信返回 true
     */
    public boolean reconciles(String varietyKey) {
        Outcome outcome = replay(events(varietyKey));
        if (outcome.conflict() != null) {
            return false;
        }
        BigDecimal replayed = outcome.batches().stream().map(Batch::remaining)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal onPage = holdingMapper.selectListByQuery(QueryWrapper.create()
                        .eq(Holding::getVarietyKey, varietyKey)
                        .eq(Holding::getStatus, HoldingStatus.HOLDING)).stream()
                .map(Holding::getShares)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (replayed.compareTo(onPage) != 0) {
            log.warn("账本回放与页面持仓不一致，该基金按就地扣减处理 varietyKey={} 回放={} 页面={}",
                    varietyKey, plain(replayed), plain(onPage));
            return false;
        }
        return true;
    }

    /**
     * 对账一致时才回放重建，不一致的基金保持就地写库的旧行为，避免静默改错账
     *
     * @param varietyKey 品种业务主键
     * @return 已重建返回 true，跳过返回 false
     */
    public boolean rebuildIfConsistent(String varietyKey) {
        if (!reconciles(varietyKey)) {
            return false;
        }
        rebuildOrFail(varietyKey);
        return true;
    }

    /**
     * 整只基金重算：变动历史里已有这条新记录时，回放一致则重建，不一致则抛业务异常并回滚
     *
     * @param varietyKey 品种业务主键
     */
    public void rebuildOrFail(String varietyKey) {
        Outcome outcome = replay(events(varietyKey));
        if (outcome.conflict() != null) {
            throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR,
                    "把这笔补录进历史后，整只基金按日期回放对不上：" + outcome.conflict()
                            + "。请先补齐缺失的买入或转换转入，再补录这笔");
        }
        rebuild(varietyKey, outcome);
    }

    /**
     * 数值转纯文本
     *
     * @param value 数值
     * @return 文本
     */
    private String plain(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    /**
     * 回放用的一次买卖事件
     */
    public record Event(LocalDate date, Long changeId, boolean buy, BigDecimal shares,
                        BigDecimal unitPrice, Long batchKey, String tradeNo, Long orderKey) {
    }

    /**
     * 回放出的一个持仓批次，带原始份额与剩余份额
     */
    public static final class Batch {

        private final Long changeId;
        private final Long batchKey;
        private final LocalDate openDate;
        private final BigDecimal costPrice;
        private final BigDecimal originalShares;
        private BigDecimal remaining;

        /**
         * 建一个回放批次
         *
         * @param changeId      对应买入留痕主键
         * @param batchKey      原持仓批次主键，可为空
         * @param openDate      建仓日
         * @param costPrice     成本价
         * @param originalShares 原始份额
         * @param remaining     剩余份额
         */
        Batch(Long changeId, Long batchKey, LocalDate openDate, BigDecimal costPrice,
              BigDecimal originalShares, BigDecimal remaining) {
            this.changeId = changeId;
            this.batchKey = batchKey;
            this.openDate = openDate;
            this.costPrice = costPrice;
            this.originalShares = originalShares;
            this.remaining = remaining;
        }

        /**
         * 取对应买入留痕主键
         *
         * @return 留痕主键
         */
        public Long changeId() {
            return changeId;
        }

        /**
         * 取原批次主键
         *
         * @return 批次主键
         */
        public Long batchKey() {
            return batchKey;
        }

        /**
         * 取建仓日
         *
         * @return 建仓日
         */
        public LocalDate openDate() {
            return openDate;
        }

        /**
         * 取成本价
         *
         * @return 成本价
         */
        public BigDecimal costPrice() {
            return costPrice;
        }

        /**
         * 取原始份额
         *
         * @return 份额
         */
        public BigDecimal originalShares() {
            return originalShares;
        }

        /**
         * 取剩余份额
         *
         * @return 份额
         */
        public BigDecimal remaining() {
            return remaining;
        }

        /**
         * 设置剩余份额
         *
         * @param remaining 份额
         */
        void setRemaining(BigDecimal remaining) {
            this.remaining = remaining;
        }
    }

    /**
     * 单个事件回放后的份额快照
     */
    public record Step(Long changeId, LocalDate date, BigDecimal beforeShares, BigDecimal afterShares,
                       BigDecimal consumedCost) {

        /**
         * 是否买入事件
         *
         * @return 买入返回 true
         */
        public boolean buy() {
            return beforeShares() == null;
        }
    }

    /**
     * 回放结果，冲突说明为空表示账本自洽
     */
    public record Outcome(List<Batch> batches, List<Step> steps, String conflict) {
    }
}
