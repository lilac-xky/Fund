package com.lilac.service.impl;

import cn.hutool.json.JSONUtil;
import com.lilac.domain.dto.maintenance.DuplicateCleanConfirmRequest;
import com.lilac.domain.entity.Holding;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.vo.DuplicateCleanResultVO;
import com.lilac.domain.vo.DuplicateCleanReviewVO;
import com.lilac.domain.vo.DuplicateCleanVO;
import com.lilac.engine.EstimateCacheInvalidator;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingStatus;
import com.lilac.enums.HoldingSourceType;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.exception.BusinessException;
import com.lilac.domain.ledger.HoldingChangeClassifier;
import com.lilac.domain.ledger.HoldingLedgerReplayer;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.HoldingMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.DuplicateCleanService;
import com.lilac.utils.ThrowUtils;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 重复数据预览与确认式清理实现，仅在预览标识有效且当前账本未变时处理明确勾选项
 */
@Service
public class DuplicateCleanServiceImpl implements DuplicateCleanService {

    private static final String TOKEN_PREFIX = "fund:duplicate:clean:";
    private static final Duration TOKEN_TTL = Duration.ofMinutes(5);

    @Resource
    private HoldingMapper holdingMapper;

    @Resource
    private HoldingChangeMapper holdingChangeMapper;

    @Resource
    private VarietyMapper varietyMapper;

    @Resource
    private HoldingLedgerReplayer holdingLedgerReplayer;

    @Resource
    private HoldingChangeClassifier changeClassifier;

    @Resource
    private EstimateCacheInvalidator estimateCacheInvalidator;

    @Resource
    private RedissonClient redissonClient;

    @Resource
    private TransactionTemplate transactionTemplate;

    /**
     * 预览疑似重复批次，不可确认的组合仅提示复核
     *
     * @return 分组列表
     */
    @Override
    public List<DuplicateCleanVO> preview() {
        return buildGroups(false).groups;
    }

    /**
     * 旧无参数入口继续拒绝，确认式入口必须带预览标识与明确批次
     *
     * @return 清理结果说明
     */
    @Override
    public String clean() {
        throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR,
                "缺少可验证的确认范围，已拒绝清理；请重新预览并改用确认式清理入口");
    }

    /**
     * 生成预览标识并保存当前账本摘要，业务表不写入
     *
     * @return 带标识的预览
     */
    @Override
    public DuplicateCleanReviewVO review() {
        ReviewSnapshot snapshot = buildGroups(false);
        String token = UUID.randomUUID().toString();
        redissonClient.getBucket(TOKEN_PREFIX + token, StringCodec.INSTANCE).set(snapshot.hash, TOKEN_TTL);
        DuplicateCleanReviewVO vo = new DuplicateCleanReviewVO();
        vo.setPreviewToken(token);
        vo.setExpiresAt(LocalDateTime.now().plus(TOKEN_TTL));
        vo.setGroups(snapshot.groups);
        return vo;
    }

    /**
     * 原子消费预览标识，在同一事务内复核账本、明确范围、删除并逐品种回放
     *
     * @param request 确认请求
     * @return 实际处理范围
     */
    @Override
    public DuplicateCleanResultVO confirm(DuplicateCleanConfirmRequest request) {
        ThrowUtils.throwIf(request == null || request.getPreviewToken() == null
                || request.getPreviewToken().isBlank(), HttpsCodeEnum.PARAMS_ERROR, "预览标识不能为空");
        ThrowUtils.throwIf(request.getRemoveHoldingIds() == null || request.getRemoveHoldingIds().isEmpty(),
                HttpsCodeEnum.PARAMS_ERROR, "必须明确选择要移除的重复批次");
        ThrowUtils.throwIf(request.getRemoveHoldingIds().stream().anyMatch(id -> id == null),
                HttpsCodeEnum.PARAMS_ERROR, "所选批次主键不能为空");
        Set<Long> selected = new LinkedHashSet<>(request.getRemoveHoldingIds());
        ThrowUtils.throwIf(selected.size() != request.getRemoveHoldingIds().size(),
                HttpsCodeEnum.PARAMS_ERROR, "所选批次不能重复");
        String redisKey = TOKEN_PREFIX + request.getPreviewToken();
        RBucket<String> bucket = redissonClient.getBucket(redisKey, StringCodec.INSTANCE);
        String expectedHash = bucket.getAndDelete();
        ThrowUtils.throwIf(expectedHash == null, HttpsCodeEnum.PARAMS_ERROR, "预览已过期或已执行，请重新预览");
        return transactionTemplate.execute(status -> {
            DuplicateCleanResultVO result = confirmInTransaction(expectedHash, selected);
            estimateCacheInvalidator.invalidateAfterCommit();
            return result;
        });
    }

    /**
     * 事务内重算账本摘要与候选，只删除明确勾选且仍可验证的真实重复
     *
     * @param expectedHash 预览时摘要
     * @param selected     勾选批次主键
     * @return 实际处理范围
     */
    private DuplicateCleanResultVO confirmInTransaction(String expectedHash, Set<Long> selected) {
        ReviewSnapshot current = buildGroups(true);
        ThrowUtils.throwIf(!expectedHash.equals(current.hash), HttpsCodeEnum.PARAMS_ERROR,
                "预览后账本已变化，请重新预览核对");
        Map<String, Set<Long>> holdingsByVariety = new LinkedHashMap<>();
        Map<Long, Long> changesByHolding = new LinkedHashMap<>();
        for (Long id : selected) {
            HoldingCandidate candidate = current.removable.get(id);
            ThrowUtils.throwIf(candidate == null, HttpsCodeEnum.PARAMS_ERROR,
                    "所选批次不在本次可确认的预览范围内，已拒绝整次清理");
            holdingsByVariety.computeIfAbsent(candidate.holding.getVarietyKey(), key -> new LinkedHashSet<>()).add(id);
            changesByHolding.put(id, candidate.related.getFirst().change().getId());
        }
        Map<String, HoldingLedgerReplayer.Outcome> replayByVariety = new LinkedHashMap<>();
        holdingsByVariety.forEach((key, ids) -> {
            Set<Long> changeIds = ids.stream().map(changesByHolding::get).collect(Collectors.toSet());
            List<HoldingLedgerReplayer.Event> events = holdingLedgerReplayer.events(key);
            List<Holding> existing = current.holdings.stream().filter(row -> key.equals(row.getVarietyKey())).toList();
            List<Holding> kept = existing.stream().filter(row -> !ids.contains(row.getId())).toList();
            HoldingLedgerReplayer.Outcome before = holdingLedgerReplayer.replay(events);
            HoldingLedgerReplayer.Outcome after = holdingLedgerReplayer.replay(events.stream()
                    .filter(event -> !changeIds.contains(event.changeId())).toList());
            ThrowUtils.throwIf(!holdingLedgerReplayer.matchesHoldings(before, existing) || !holdingLedgerReplayer.matchesHoldings(after, kept)
                            || !sameSellCosts(before, after), HttpsCodeEnum.PARAMS_ERROR,
                    "原账本不一致或清理会改变未选批次及历史卖出成本，已拒绝整次清理");
            replayByVariety.put(key, after);
        });
        DuplicateCleanResultVO result = new DuplicateCleanResultVO();
        changesByHolding.forEach((id, changeId) -> {
            ThrowUtils.throwIf(holdingChangeMapper.deleteById(changeId) != 1 || holdingMapper.deleteById(id) != 1,
                    HttpsCodeEnum.OPERATION_ERROR, "批次或流水已变化，已撤回整次清理");
            result.getRemovedChangeIds().add(changeId);
            result.getRemovedHoldingIds().add(id);
        });
        replayByVariety.forEach((key, outcome) -> {
            holdingLedgerReplayer.rebuild(key, outcome);
            result.getRebuiltVarietyKeys().add(key);
        });
        result.setMessage("已清理 " + result.getRemovedHoldingIds().size() + " 个明确选择的重复批次及其关联流水");
        return result;
    }

    /**
     * 核对历史卖出的消耗成本及流水身份
     */
    private boolean sameSellCosts(HoldingLedgerReplayer.Outcome before, HoldingLedgerReplayer.Outcome after) {
        var beforeSells = before.steps().stream().filter(step -> !step.buy()).toList();
        var afterSells = after.steps().stream().filter(step -> !step.buy()).toList();
        if (beforeSells.size() != afterSells.size()) {
            return false;
        }
        for (int i = 0; i < beforeSells.size(); i++) {
            if (!Objects.equals(beforeSells.get(i).changeId(), afterSells.get(i).changeId())
                    || !equalAmount(beforeSells.get(i).consumedCost(), afterSells.get(i).consumedCost())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 比较两项金额或份额，忽略小数位数差异
     */
    private boolean equalAmount(BigDecimal a, BigDecimal b) {
        return a != null && b != null && a.compareTo(b) == 0;
    }

    /**
     * 构建分组与账本摘要，相同签名先分开可靠交易号和不可靠候选
     *
     * @return 快照
     */
    private ReviewSnapshot buildGroups(boolean lock) {
        QueryWrapper holdingQuery = QueryWrapper.create().orderBy(Holding::getId, true);
        QueryWrapper changeQuery = QueryWrapper.create().orderBy(HoldingChange::getId, true);
        if (lock) {
            varietyMapper.selectListByQuery(QueryWrapper.create().orderBy(Variety::getVarietyKey, true).forUpdate());
            holdingQuery.forUpdate();
            changeQuery.forUpdate();
        }
        List<Holding> allHoldings = holdingMapper.selectListByQuery(holdingQuery);
        List<HoldingChange> allChanges = holdingChangeMapper.selectListByQuery(changeQuery);
        List<HoldingChangeClassifier.ResolvedChange> resolved = changeClassifier.resolve(allChanges);
        Map<Long, List<HoldingChangeClassifier.ResolvedChange>> byHolding = new LinkedHashMap<>();
        Set<Long> referencedChanges = new LinkedHashSet<>();
        Set<String> unresolvedVarieties = new LinkedHashSet<>();
        for (HoldingChangeClassifier.ResolvedChange item : resolved) {
            if (item.change().getHoldingId() != null) {
                byHolding.computeIfAbsent(item.change().getHoldingId(), key -> new ArrayList<>()).add(item);
            }
            if (item.classification().relatedChangeId() != null) {
                referencedChanges.add(item.classification().relatedChangeId());
            }
            if (item.needsReview()) {
                unresolvedVarieties.add(item.change().getVarietyKey());
            }
        }
        Map<String, Variety> varieties = varietyMap();
        Map<String, List<HoldingCandidate>> buckets = new LinkedHashMap<>();
        List<HoldingCandidate> candidates = new ArrayList<>();
        for (Holding holding : allHoldings) {
            if (holding.getStatus() != HoldingStatus.HOLDING) {
                continue;
            }
            List<HoldingChangeClassifier.ResolvedChange> related = byHolding.getOrDefault(holding.getId(), List.of());
            boolean reliable = !unresolvedVarieties.contains(holding.getVarietyKey()) && related.size() == 1
                    && isUnconsumedBuy(holding, related.getFirst(), referencedChanges);
            String tradeNo = reliable ? related.get(0).change().getTradeNo().trim() : null;
            String signature = signatureOf(holding);
            candidates.add(new HoldingCandidate(holding, related, reliable, tradeNo, signature));
        }
        Map<String, String> firstReliableKey = new LinkedHashMap<>();
        for (HoldingCandidate candidate : candidates) {
            if (candidate.reliable) {
                firstReliableKey.putIfAbsent(candidate.signature, candidate.signature + "|T:" + candidate.tradeNo);
            }
        }
        for (HoldingCandidate candidate : candidates) {
            String key = candidate.reliable ? candidate.signature + "|T:" + candidate.tradeNo
                    : firstReliableKey.getOrDefault(candidate.signature, candidate.signature + "|REVIEW");
            buckets.computeIfAbsent(key, ignored -> new ArrayList<>()).add(candidate);
        }
        List<DuplicateCleanVO> groups = new ArrayList<>();
        Map<Long, HoldingCandidate> removable = new LinkedHashMap<>();
        for (List<HoldingCandidate> bucket : buckets.values()) {
            if (bucket.size() < 2) {
                continue;
            }
            bucket.sort(Comparator.comparing(c -> c.holding.getId()));
            boolean reliable = bucket.stream().allMatch(c -> c.reliable);
            boolean sameTradeNo = reliable && bucket.stream().map(c -> c.tradeNo).distinct().count() == 1;
            boolean reviewOnly = !(reliable && sameTradeNo);
            Holding keep = bucket.get(0).holding;
            Variety variety = varieties.get(keep.getVarietyKey());
            DuplicateCleanVO vo = new DuplicateCleanVO();
            vo.setVarietyKey(keep.getVarietyKey());
            vo.setVarietyName(variety == null ? keep.getVarietyKey() : variety.getVarietyName());
            vo.setVarietyCode(variety == null ? null : variety.getVarietyCode());
            vo.setShares(keep.getShares());
            vo.setCostPrice(keep.getCostPrice());
            vo.setOpenDate(keep.getOpenDate());
            vo.setCount(bucket.size());
            vo.setKeepId(keep.getId().toString());
            vo.setReviewOnly(reviewOnly);
            vo.setReason(reviewOnly
                    ? "缺少可靠相同交易身份、关联撤销/审计/部分卖出或非买入候选，仅提示复核，不能清理"
                    : "同一可靠交易号、同品种同份额同成本同建仓日，可仅清理明确勾选的后续重复批次");
            List<Long> removeIds = new ArrayList<>();
            List<Long> removeChangeIds = new ArrayList<>();
            BigDecimal expectedShares = BigDecimal.ZERO;
            for (int i = 1; i < bucket.size(); i++) {
                HoldingCandidate candidate = bucket.get(i);
                removeIds.add(candidate.holding.getId());
                if (!reviewOnly && candidate.related.size() == 1
                        && candidate.related.get(0).change().getId() != null) {
                    removeChangeIds.add(candidate.related.getFirst().change().getId());
                    removable.put(candidate.holding.getId(), candidate);
                }
                expectedShares = expectedShares.add(candidate.holding.getShares() == null
                        ? BigDecimal.ZERO : candidate.holding.getShares());
            }
            vo.setRemoveIds(removeIds.stream().map(String::valueOf).collect(Collectors.joining(",")));
            vo.setRemoveChangeIds(reviewOnly ? "" : removeChangeIds.stream().map(String::valueOf)
                    .collect(Collectors.joining(",")));
            vo.setExpectedRemoveShares(expectedShares);
            groups.add(vo);
        }
        return new ReviewSnapshot(groups, hashOf(allHoldings, allChanges), removable, allHoldings);
    }

    /**
     * 确认批次仍完整持有一条可识别且未被引用的普通账单买入
     */
    private boolean isUnconsumedBuy(Holding holding, HoldingChangeClassifier.ResolvedChange item,
                                    Set<Long> referencedChanges) {
        HoldingChange change = item.change();
        String tradeNo = change.getTradeNo();
        String note = Objects.toString(change.getNote(), "");
        return item.isEffectiveTrade()
                && item.classification().sourceType() == HoldingSourceType.ALIPAY_IMPORT
                && change.getChangeType() == HoldingChangeType.BUY && change.getId() != null
                && !referencedChanges.contains(change.getId())
                && Objects.equals(holding.getVarietyKey(), change.getVarietyKey())
                && tradeNo != null && !tradeNo.isBlank() && !tradeNo.contains("#")
                && !note.contains("转换") && !note.contains("补录") && !note.contains("再投")
                && equalAmount(change.getShares(), holding.getShares())
                && equalAmount(change.getUnitPrice(), holding.getCostPrice())
                && Objects.equals(holding.getOpenDate(), change.getOpenDate());
    }

    /**
     * 计算全账本摘要，任何持仓或流水内容变化都会使旧预览失效
     *
     * @param holdings 全部批次
     * @param changes  全部流水
     * @return 十六进制摘要
     */
    private String hashOf(List<Holding> holdings, List<HoldingChange> changes) {
        String payload = JSONUtil.toJsonStr(holdings) + "|" + JSONUtil.toJsonStr(changes);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new BusinessException(HttpsCodeEnum.SYSTEM_ERROR, "无法生成账本摘要：" + e.getMessage());
        }
    }

    /**
     * 拼批次的去重签名
     *
     * @param holding 批次
     * @return 签名
     */
    private String signatureOf(Holding holding) {
        return holding.getVarietyKey() + "|" + plain(holding.getShares()) + "|"
                + plain(holding.getCostPrice()) + "|" + holding.getOpenDate();
    }

    /**
     * 保留实际数值精度
     *
     * @param value 数值
     * @return 文本
     */
    private String plain(BigDecimal value) {
        return value == null ? "" : value.stripTrailingZeros().toPlainString();
    }

    /**
     * 品种主键到品种
     *
     * @return 品种映射
     */
    private Map<String, Variety> varietyMap() {
        return varietyMapper.selectListByQuery(QueryWrapper.create()).stream()
                .filter(item -> item.getVarietyKey() != null)
                .collect(Collectors.toMap(Variety::getVarietyKey, item -> item, (left, right) -> left));
    }

    /**
     * 单个批次及其唯一关联流水
     */
    private record HoldingCandidate(Holding holding,
                                    List<HoldingChangeClassifier.ResolvedChange> related,
                                    boolean reliable, String tradeNo, String signature) {
    }

    /**
     * 预览分组与账本摘要
     */
    private record ReviewSnapshot(List<DuplicateCleanVO> groups, String hash,
                                  Map<Long, HoldingCandidate> removable, List<Holding> holdings) {
    }
}
