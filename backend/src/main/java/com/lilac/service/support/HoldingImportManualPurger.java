package com.lilac.service.support;

import cn.hutool.crypto.SecureUtil;
import cn.hutool.json.JSONUtil;
import com.lilac.domain.dto.holding.HoldingImportMatch;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.ledger.HoldingChangeClassifier;
import com.lilac.domain.ledger.HoldingLedgerReplayer;
import com.lilac.enums.HoldingSourceType;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.exception.BusinessException;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.utils.ThrowUtils;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 核对账单与手工流水的对应关系，校验通过后给出本组替换计划，不写账本
 */
@Component
public class HoldingImportManualPurger {

    /**
     * 单条手工流水最多保留的汇总候选方案数，超过即视为歧义
     */
    private static final int MAX_AGGREGATE_SETS = 8;

    /**
     * 汇总候选走折半枚举的账单行数上限，超过改用带预算的回溯
     */
    private static final int MEET_IN_MIDDLE_LIMIT = 32;

    /**
     * 回溯搜索的节点预算，超出预算按未能确认处理
     */
    private static final int DFS_NODE_BUDGET = 500_000;

    @Resource
    private HoldingChangeMapper holdingChangeMapper;

    @Resource
    private HoldingLedgerReplayer ledgerReplayer;

    @Resource
    private HoldingChangeClassifier changeClassifier;

    /**
     * 将用户选中的流水按请求中的品种归属分配，拒绝未知或跨范围的主键
     */
    public Map<String, Set<Long>> allocate(List<HoldingImportRow> rows, List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        Set<Long> requested = new HashSet<>(ids);
        ThrowUtils.throwIf(requested.contains(null) || requested.size() != ids.size(), HttpsCodeEnum.PARAMS_ERROR,
                "替换流水主键不能为空或重复");
        Set<String> keys = rows.stream().map(HoldingImportRow::getVarietyKey).collect(Collectors.toSet());
        List<HoldingChange> changes = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .in(HoldingChange::getId, requested));
        ThrowUtils.throwIf(changes.size() != requested.size()
                        || changes.stream().anyMatch(change -> !keys.contains(change.getVarietyKey())),
                HttpsCodeEnum.PARAMS_ERROR, "所选流水已变化或不在本次账单范围内，请重新预览");
        return changes.stream().collect(Collectors.groupingBy(HoldingChange::getVarietyKey,
                Collectors.mapping(HoldingChange::getId, Collectors.toSet())));
    }

    /**
     * 将显式对应关系按原流水的品种归属分配，只校验结构与范围，不判断对应是否仍成立
     */
    public Map<String, List<HoldingImportMatch>> allocateMatches(List<HoldingImportRow> rows,
                                                                List<HoldingImportMatch> matches) {
        if (matches == null || matches.isEmpty()) {
            return Map.of();
        }
        Set<String> keys = rows.stream().map(HoldingImportRow::getVarietyKey).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Set<Long> ids = new LinkedHashSet<>();
        for (HoldingImportMatch match : matches) {
            ThrowUtils.throwIf(match == null, HttpsCodeEnum.PARAMS_ERROR, "替换对应关系不能为空");
            ids.add(parseId(match.getChangeId(), "替换映射缺少原手工流水主键，请重新预览"));
        }
        List<HoldingChange> changes = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .in(HoldingChange::getId, ids));
        Map<Long, HoldingChange> byId = changes.stream()
                .collect(Collectors.toMap(HoldingChange::getId, change -> change, (left, right) -> left));
        ThrowUtils.throwIf(byId.size() != ids.size()
                        || changes.stream().anyMatch(change -> !keys.contains(change.getVarietyKey())),
                HttpsCodeEnum.PARAMS_ERROR, "所选流水已变化或不在本次账单范围内，请重新预览");
        Map<String, List<HoldingImportMatch>> allocated = new LinkedHashMap<>();
        for (HoldingImportMatch match : matches) {
            HoldingChange change = byId.get(parseId(match.getChangeId(), "替换映射缺少原手工流水主键，请重新预览"));
            allocated.computeIfAbsent(change.getVarietyKey(), key -> new ArrayList<>()).add(match);
        }
        return allocated;
    }

    /**
     * 校验本组选择并生成替换计划，存在未解决歧义时抛业务异常阻止该组写入
     */
    public ReplacementPlan plan(List<HoldingImportRow> unit, Map<String, Set<Long>> allocated,
                                Map<String, String> revisions,
                                Map<String, List<HoldingImportMatch>> explicitMatches) {
        Map<String, List<HoldingImportRow>> byKey = rowsByKey(unit);
        Map<String, List<Replacement>> byVariety = new LinkedHashMap<>();
        for (Map.Entry<String, List<HoldingImportRow>> entry : byKey.entrySet()) {
            String key = entry.getKey();
            ledgerReplayer.assertNoUnresolvedRevocation(key);
            List<HoldingImportRow> rows = entry.getValue();
            List<ManualMatch> matches = matches(key, rows);
            Map<Long, ManualMatch> matchById = matches.stream()
                    .collect(Collectors.toMap(match -> match.change().getId(), match -> match, (left, right) -> left));
            Set<Long> legacySelected = allocated == null ? Set.of() : allocated.getOrDefault(key, Set.of());
            List<HoldingImportMatch> explicit = explicitMatches == null ? List.of()
                    : explicitMatches.getOrDefault(key, List.of());
            Map<Long, CandidateSet> chosen = new LinkedHashMap<>();
            Map<String, Long> ownerByTradeNo = new LinkedHashMap<>();
            Set<Long> explicitIds = new HashSet<>();
            for (HoldingImportMatch match : explicit) {
                Long id = parseId(match.getChangeId(), "替换映射缺少原手工流水主键，请重新预览");
                ThrowUtils.throwIf(!explicitIds.add(id), HttpsCodeEnum.PARAMS_ERROR,
                        "同一条手工流水不能重复提交替换对应关系，请重新预览");
                ManualMatch found = matchById.get(id);
                ThrowUtils.throwIf(found == null, HttpsCodeEnum.PARAMS_ERROR,
                        "所选流水与本次账单方向、日期或金额不符，请重新预览");
                ThrowUtils.throwIf(match.getRevision() == null
                                || !revisionOf(found.change()).equals(match.getRevision()),
                        HttpsCodeEnum.PARAMS_ERROR, "手工流水已变化或缺少本次预览版本，请重新预览");
                List<String> tradeNos = normalizeTradeNos(match.getTradeNos());
                ThrowUtils.throwIf(tradeNos.isEmpty(), HttpsCodeEnum.PARAMS_ERROR,
                        "请选择与原手工流水对应的账单交易号，请重新预览");
                List<HoldingImportRow> chosenRows = rowsForTradeNos(rows, tradeNos);
                ThrowUtils.throwIf(chosenRows == null, HttpsCodeEnum.PARAMS_ERROR,
                        "所选账单已不在本次导入范围内，请重新预览");
                ThrowUtils.throwIf(!isCandidateSet(found, chosenRows, rows), HttpsCodeEnum.PARAMS_ERROR,
                        "所选账单与手工流水的日期、方向、金额或份额不符，请重新预览");
                claim(ownerByTradeNo, tradeNos, id);
                if (legacySelected.contains(id)) {
                    ThrowUtils.throwIf(found.incomplete() || found.candidateSets().size() != 1
                                    || !sameTradeNoSet(found.candidateSets().get(0).tradeNos(), tradeNos),
                            HttpsCodeEnum.PARAMS_ERROR, "两套替换选择不一致，请重新预览");
                }
                chosen.put(id, new CandidateSet(chosenRows, tradeNos));
            }
            for (Long id : legacySelected) {
                if (explicitIds.contains(id)) {
                    continue;
                }
                ManualMatch found = matchById.get(id);
                ThrowUtils.throwIf(found == null, HttpsCodeEnum.PARAMS_ERROR,
                        "所选流水与本次账单方向、日期或金额不符，请重新预览");
                ThrowUtils.throwIf(found.incomplete() || found.candidateSets().size() != 1,
                        HttpsCodeEnum.PARAMS_ERROR,
                        found.reason() == null ? "该手工流水存在多个账单对应方案，请先选择要替换的账单"
                                : found.reason());
                String revision = revisions == null ? null : revisions.get(id.toString());
                ThrowUtils.throwIf(revision == null || !revisionOf(found.change()).equals(revision),
                        HttpsCodeEnum.PARAMS_ERROR, "手工流水已变化或缺少本次预览版本，请重新预览");
                CandidateSet only = found.candidateSets().get(0);
                claim(ownerByTradeNo, only.tradeNos(), id);
                chosen.put(id, only);
            }
            for (ManualMatch match : matches) {
                if (chosen.containsKey(match.change().getId())) {
                    continue;
                }
                // 候选搜索被截断时，不能因为已展示的候选都被认领就当作已确认
                boolean unresolved = match.incomplete() || match.candidateSets().stream().anyMatch(set ->
                        set.tradeNos().stream().noneMatch(ownerByTradeNo::containsKey));
                if (!unresolved) {
                    continue;
                }
                ThrowUtils.throwIf(match.ambiguous(), HttpsCodeEnum.PARAMS_ERROR,
                        match.reason() == null ? "手工流水与账单存在多种对应关系，请先明确选择要替换的手工流水与账单"
                                : match.reason());
                throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR,
                        "该基金存在疑似重叠的手工流水，请明确选择替换或关闭替换后保留");
            }
            if (!chosen.isEmpty()) {
                List<Replacement> list = new ArrayList<>();
                for (Map.Entry<Long, CandidateSet> item : chosen.entrySet()) {
                    list.add(new Replacement(matchById.get(item.getKey()).change(), item.getValue().rows()));
                }
                byVariety.put(key, list);
            }
        }
        return new ReplacementPlan(byVariety);
    }

    /**
     * 返回同一品种下有账单明细可核对的手工流水及全部候选方案，预览与提交共用
     */
    public List<ManualMatch> matches(String varietyKey, List<HoldingImportRow> rows) {
        List<HoldingChangeClassifier.ResolvedChange> resolved = changeClassifier.resolve(
                holdingChangeMapper.selectListByQuery(QueryWrapper.create().eq(HoldingChange::getVarietyKey, varietyKey)));
        if (resolved.stream().anyMatch(HoldingChangeClassifier.ResolvedChange::needsReview)) {
            return List.of();
        }
        Set<Long> referencedIds = resolved.stream().map(item -> item.classification().relatedChangeId())
                .filter(Objects::nonNull).collect(Collectors.toSet());
        List<ManualMatch> found = new ArrayList<>();
        for (var item : resolved) {
            HoldingChange change = item.change();
            if (!item.isEffectiveTrade() || item.classification().sourceType() != HoldingSourceType.MANUAL
                    || referencedIds.contains(change.getId()) || !ordinaryManualTrade(change)) {
                continue;
            }
            List<HoldingImportRow> direction = billRowsOf(change, rows);
            List<CandidateSet> sets = new ArrayList<>();
            boolean incomplete = false;
            List<HoldingImportRow> singles = direction.stream()
                    .filter(row -> change.getOpenDate().equals(row.getTradeDate())
                            && sameQuantity(change, List.of(row)))
                    .toList();
            if (!singles.isEmpty()) {
                for (HoldingImportRow row : singles) {
                    sets.add(candidateSetOf(List.of(row)));
                }
            } else if (direction.size() > 1) {
                AggregateSearch search = aggregateSearch(change, direction);
                search.sets().forEach(rowsOfSet -> sets.add(candidateSetOf(rowsOfSet)));
                incomplete = search.incomplete();
            }
            if (sets.isEmpty() && !incomplete) {
                continue;
            }
            if (sets.isEmpty()) {
                sets.add(candidateSetOf(direction));
            }
            found.add(new ManualMatch(change, List.copyOf(sets), false, null, incomplete));
        }
        Map<String, Long> ownerCount = new HashMap<>();
        for (ManualMatch match : found) {
            match.candidateSets().stream().flatMap(set -> set.tradeNos().stream()).distinct()
                    .forEach(tradeNo -> ownerCount.merge(tradeNo, 1L, Long::sum));
        }
        List<ManualMatch> result = new ArrayList<>();
        for (ManualMatch match : found) {
            boolean multiple = match.candidateSets().size() > 1;
            boolean shared = match.candidateSets().stream().flatMap(set -> set.tradeNos().stream())
                    .anyMatch(tradeNo -> ownerCount.getOrDefault(tradeNo, 0L) > 1);
            boolean incomplete = match.incomplete();
            boolean ambiguous = multiple || shared || incomplete;
            String reason = reasonOf(match, multiple, shared, incomplete);
            result.add(new ManualMatch(match.change(), match.candidateSets(), ambiguous, reason, incomplete));
        }
        return result;
    }

    /**
     * 拼歧义原因，分别说明多个方案、共享账单与搜索未确认三类情形
     */
    private String reasonOf(ManualMatch match, boolean multiple, boolean shared, boolean incomplete) {
        List<String> reasons = new ArrayList<>();
        if (multiple) {
            boolean allSingles = match.candidateSets().stream().allMatch(set -> set.rows().size() == 1);
            if (allSingles) {
                reasons.add("有 " + match.candidateSets().size() + " 笔同日同额账单，请先选择与手工记录对应的一笔");
            } else {
                reasons.add("存在多组账单明细都与该手工流水对应，请先选择完整的一组");
            }
        }
        if (shared) {
            reasons.add("同一笔账单同时对应多条手工流水，请先明确哪条原流水对应哪笔账单");
        }
        if (incomplete) {
            reasons.add("账单明细较多，候选未能全部确认，请明确选择对应账单或关闭替换");
        }
        return reasons.isEmpty() ? null : String.join("；", reasons);
    }

    /**
     * 把选中的交易号记到一个原流水名下，重复认领直接拒绝
     */
    private void claim(Map<String, Long> ownerByTradeNo, List<String> tradeNos, Long changeId) {
        for (String tradeNo : tradeNos) {
            ThrowUtils.throwIf(ownerByTradeNo.putIfAbsent(tradeNo, changeId) != null, HttpsCodeEnum.PARAMS_ERROR,
                    "同一笔账单不能用来替换多条手工流水，请重新选择");
        }
    }

    /**
     * 返回该手工流水同方向、可核对的账单行
     */
    private List<HoldingImportRow> billRowsOf(HoldingChange change, List<HoldingImportRow> rows) {
        return rows.stream()
                .filter(row -> row != null && change.getChangeType().name().equalsIgnoreCase(row.getAction()))
                .filter(row -> row.getTradeDate() != null && row.getTradeNo() != null && !row.getTradeNo().isBlank())
                .toList();
    }

    /**
     * 判断一组选中的账单行是否仍构成该手工流水的合法候选方案
     */
    private boolean isCandidateSet(ManualMatch match, List<HoldingImportRow> chosenRows,
                                   List<HoldingImportRow> rows) {
        HoldingChange change = match.change();
        List<HoldingImportRow> direction = billRowsOf(change, rows);
        Set<HoldingImportRow> directionSet = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        directionSet.addAll(direction);
        if (chosenRows.stream().anyMatch(row -> !directionSet.contains(row))) {
            return false;
        }
        boolean hasSingle = direction.stream()
                .anyMatch(row -> change.getOpenDate().equals(row.getTradeDate())
                        && sameQuantity(change, List.of(row)));
        if (chosenRows.size() == 1) {
            HoldingImportRow only = chosenRows.get(0);
            return change.getOpenDate().equals(only.getTradeDate()) && sameQuantity(change, chosenRows);
        }
        // 已有同日单笔命中时只认单笔方案，不能再用汇总方案
        return !hasSingle && sameQuantity(change, chosenRows);
    }

    /**
     * 按交易号在当前组已选行中找账单，任何一个不在范围内都返回 null
     */
    private List<HoldingImportRow> rowsForTradeNos(List<HoldingImportRow> rows, List<String> tradeNos) {
        Map<String, HoldingImportRow> byTradeNo = new HashMap<>();
        for (HoldingImportRow row : rows) {
            if (row.getTradeNo() != null) {
                byTradeNo.putIfAbsent(row.getTradeNo().strip(), row);
            }
        }
        List<HoldingImportRow> chosen = new ArrayList<>();
        for (String tradeNo : tradeNos) {
            HoldingImportRow row = byTradeNo.get(tradeNo);
            if (row == null) {
                return null;
            }
            chosen.add(row);
        }
        return chosen;
    }

    /**
     * 规范化提交的交易号：去空白、拒绝空值与重复项
     */
    private List<String> normalizeTradeNos(List<String> tradeNos) {
        if (tradeNos == null || tradeNos.isEmpty()) {
            return List.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String tradeNo : tradeNos) {
            ThrowUtils.throwIf(tradeNo == null || tradeNo.isBlank(), HttpsCodeEnum.PARAMS_ERROR,
                    "候选账单交易号不能为空，请重新预览");
            String value = tradeNo.strip();
            ThrowUtils.throwIf(!normalized.add(value), HttpsCodeEnum.PARAMS_ERROR,
                    "候选账单交易号不能重复，请重新预览");
        }
        List<String> result = new ArrayList<>(normalized);
        result.sort(Comparator.naturalOrder());
        return result;
    }

    /**
     * 判断两组交易号是否指向同一组账单，忽略顺序
     */
    private boolean sameTradeNoSet(List<String> left, List<String> right) {
        Set<String> a = left == null ? Set.of() : left.stream().map(String::strip).collect(Collectors.toSet());
        Set<String> b = right == null ? Set.of() : right.stream().map(String::strip).collect(Collectors.toSet());
        return a.equals(b);
    }

    /**
     * 按品种拆分本次提交的行
     */
    private Map<String, List<HoldingImportRow>> rowsByKey(List<HoldingImportRow> unit) {
        Map<String, List<HoldingImportRow>> byKey = new LinkedHashMap<>();
        for (HoldingImportRow row : unit) {
            if (row.getVarietyKey() != null) {
                byKey.computeIfAbsent(row.getVarietyKey(), key -> new ArrayList<>()).add(row);
            }
        }
        return byKey;
    }

    /**
     * 检查手工交易有核对所需数据并排除转换、补录和再投资
     */
    private boolean ordinaryManualTrade(HoldingChange change) {
        String note = Objects.toString(change.getNote(), "");
        return change.getId() != null && change.getChangeType() != null
                && change.getOpenDate() != null && change.getShares() != null && change.getUnitPrice() != null
                && (change.getTradeNo() == null || change.getTradeNo().isBlank())
                && !note.contains("转换") && !note.contains("补录") && !note.contains("再投");
    }

    /**
     * 按已知份额或按分计的同方向合计金额核对一条或一组合计交易
     */
    private boolean sameQuantity(HoldingChange change, List<HoldingImportRow> rows) {
        if (rows.isEmpty()) {
            return false;
        }
        if (rows.stream().allMatch(row -> row.getShares() != null && row.getShares().signum() > 0)) {
            return rows.stream().map(HoldingImportRow::getShares).reduce(BigDecimal.ZERO, BigDecimal::add)
                    .compareTo(change.getShares()) == 0;
        }
        if (rows.stream().anyMatch(row -> row.getAmount() == null || row.getAmount().signum() <= 0)) {
            return false;
        }
        BigDecimal amount = rows.stream().map(row -> row.getAmount().setScale(2, RoundingMode.HALF_UP))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return amount.compareTo(change.getShares().multiply(change.getUnitPrice())
                .setScale(2, RoundingMode.HALF_UP)) == 0;
    }

    /**
     * 把一组账单行与交易号打包成候选方案
     */
    private CandidateSet candidateSetOf(List<HoldingImportRow> rows) {
        List<String> tradeNos = rows.stream().map(row -> row.getTradeNo().strip()).distinct().toList();
        return new CandidateSet(List.copyOf(rows), tradeNos);
    }

    /**
     * 汇总候选搜索：优先折半枚举，行数较多时改用带预算的回溯
     */
    private AggregateSearch aggregateSearch(HoldingChange change, List<HoldingImportRow> direction) {
        BigDecimal target;
        BigDecimal[] values = new BigDecimal[direction.size()];
        int scale;
        boolean shareMode = direction.stream().allMatch(row -> row.getShares() != null
                && row.getShares().signum() > 0);
        if (shareMode) {
            target = change.getShares();
            scale = Math.max(2, target.scale());
            for (int i = 0; i < direction.size(); i++) {
                values[i] = direction.get(i).getShares();
                scale = Math.max(scale, values[i].scale());
            }
        } else if (direction.stream().allMatch(row -> row.getAmount() != null && row.getAmount().signum() > 0)) {
            // 金额口径统一按分四舍五入，与提交复验的 sameQuantity 保持一致
            scale = 2;
            target = change.getShares().multiply(change.getUnitPrice()).setScale(scale, RoundingMode.HALF_UP);
            for (int i = 0; i < direction.size(); i++) {
                values[i] = direction.get(i).getAmount().setScale(scale, RoundingMode.HALF_UP);
            }
        } else {
            return new AggregateSearch(List.of(), false);
        }
        long targetUnits;
        long[] units = new long[values.length];
        try {
            targetUnits = target.setScale(scale, RoundingMode.HALF_UP).movePointRight(scale).longValueExact();
            for (int i = 0; i < values.length; i++) {
                units[i] = values[i].setScale(scale, RoundingMode.HALF_UP).movePointRight(scale).longValueExact();
            }
        } catch (ArithmeticException e) {
            return new AggregateSearch(List.of(), false);
        }
        if (targetUnits <= 0) {
            return new AggregateSearch(List.of(), false);
        }
        if (direction.size() <= MEET_IN_MIDDLE_LIMIT) {
            return searchByMeetInMiddle(units, targetUnits, direction);
        }
        return searchByBacktracking(units, targetUnits, direction);
    }

    /**
     * 折半枚举求汇总候选，找到上限方案数即停
     */
    private AggregateSearch searchByMeetInMiddle(long[] values, long target, List<HoldingImportRow> rows) {
        int n = values.length;
        int leftCount = n / 2;
        int rightCount = n - leftCount;
        int leftLimit = 1 << leftCount;
        int rightLimit = 1 << rightCount;
        long[] leftSums = new long[leftLimit];
        int[] leftSizes = new int[leftLimit];
        for (int mask = 1; mask < leftLimit; mask++) {
            int bit = Integer.numberOfTrailingZeros(mask);
            int previous = mask & (mask - 1);
            leftSums[mask] = leftSums[previous] + values[bit];
            leftSizes[mask] = leftSizes[previous] + 1;
        }
        long[] rightSums = new long[rightLimit];
        int[] rightSizes = new int[rightLimit];
        for (int mask = 1; mask < rightLimit; mask++) {
            int bit = Integer.numberOfTrailingZeros(mask);
            int previous = mask & (mask - 1);
            rightSums[mask] = rightSums[previous] + values[leftCount + bit];
            rightSizes[mask] = rightSizes[previous] + 1;
        }
        Integer[] order = new Integer[rightLimit];
        for (int i = 0; i < rightLimit; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingLong(mask -> rightSums[mask]));
        long[] sortedSums = new long[rightLimit];
        for (int i = 0; i < rightLimit; i++) {
            sortedSums[i] = rightSums[order[i]];
        }
        List<List<HoldingImportRow>> sets = new ArrayList<>();
        boolean truncated = false;
        outer:
        for (int leftMask = 0; leftMask < leftLimit; leftMask++) {
            long need = target - leftSums[leftMask];
            int low = lowerBound(sortedSums, need);
            int high = upperBound(sortedSums, need);
            for (int index = low; index < high; index++) {
                int rightMask = order[index];
                if (leftSizes[leftMask] + rightSizes[rightMask] < 2) {
                    continue;
                }
                if (sets.size() >= MAX_AGGREGATE_SETS) {
                    truncated = true;
                    break outer;
                }
                List<HoldingImportRow> subset = new ArrayList<>();
                for (int bit = 0; bit < leftCount; bit++) {
                    if ((leftMask & (1 << bit)) != 0) {
                        subset.add(rows.get(bit));
                    }
                }
                for (int bit = 0; bit < rightCount; bit++) {
                    if ((rightMask & (1 << bit)) != 0) {
                        subset.add(rows.get(leftCount + bit));
                    }
                }
                sets.add(subset);
            }
        }
        return new AggregateSearch(sets, truncated);
    }

    /**
     * 二分查找第一个不小于目标的下标
     */
    private int lowerBound(long[] sorted, long target) {
        int low = 0;
        int high = sorted.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (sorted[mid] < target) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    /**
     * 二分查找第一个大于目标的下标
     */
    private int upperBound(long[] sorted, long target) {
        int low = 0;
        int high = sorted.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (sorted[mid] <= target) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    /**
     * 行数较多时按值从大到小回溯找候选，节点超预算标记为未确认
     */
    private AggregateSearch searchByBacktracking(long[] values, long target, List<HoldingImportRow> rows) {
        int n = values.length;
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingLong((Integer index) -> values[index]).reversed()
                .thenComparing(index -> index));
        long[] sorted = new long[n];
        int[] origin = new int[n];
        for (int i = 0; i < n; i++) {
            sorted[i] = values[order[i]];
            origin[i] = order[i];
        }
        long[] suffix = new long[n + 1];
        for (int i = n - 1; i >= 0; i--) {
            suffix[i] = suffix[i + 1] + sorted[i];
        }
        SearchBudget budget = new SearchBudget(DFS_NODE_BUDGET);
        List<List<HoldingImportRow>> sets = new ArrayList<>();
        int[] path = new int[n];
        backtrack(0, 0L, 0, target, sorted, suffix, origin, path, rows, sets, budget);
        return new AggregateSearch(sets, budget.exhausted);
    }

    /**
     * 回溯枚举子集，所有值为正，超出目标或剩余总和不够时剪枝
     */
    private void backtrack(int index, long sum, int depth, long target, long[] values, long[] suffix,
                           int[] origin, int[] path, List<HoldingImportRow> rows,
                           List<List<HoldingImportRow>> sets, SearchBudget budget) {
        if (sets.size() >= MAX_AGGREGATE_SETS) {
            budget.exhausted = true;
            return;
        }
        if (budget.remaining-- <= 0) {
            budget.exhausted = true;
            return;
        }
        if (sum == target) {
            if (depth >= 2) {
                List<HoldingImportRow> subset = new ArrayList<>();
                for (int i = 0; i < depth; i++) {
                    subset.add(rows.get(origin[path[i]]));
                }
                sets.add(subset);
            }
            return;
        }
        if (index >= values.length || sum > target || sum + suffix[index] < target) {
            return;
        }
        path[depth] = index;
        backtrack(index + 1, sum + values[index], depth + 1, target, values, suffix, origin, path,
                rows, sets, budget);
        if (sets.size() >= MAX_AGGREGATE_SETS) {
            budget.exhausted = true;
            return;
        }
        backtrack(index + 1, sum, depth, target, values, suffix, origin, path, rows, sets, budget);
    }

    /**
     * 解析字符串主键，非法值直接按参数错误拒绝
     */
    private Long parseId(String raw, String message) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR, message);
        }
        try {
            return Long.valueOf(raw.strip());
        } catch (NumberFormatException e) {
            throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR, message);
        }
    }

    /**
     * 生成预览版本，流水同一主键的内容更新也会使旧确认失效
     */
    public String revisionOf(HoldingChange change) {
        return SecureUtil.sha256(JSONUtil.toJsonStr(change));
    }

    /**
     * 一条手工流水的全部候选方案、是否歧义及原因
     */
    public record ManualMatch(HoldingChange change, List<CandidateSet> candidateSets, boolean ambiguous,
                              String reason, boolean incomplete) {
    }

    /**
     * 一组可整体确认的候选账单行与交易号
     */
    public record CandidateSet(List<HoldingImportRow> rows, List<String> tradeNos) {
    }

    /**
     * 一条已确认要替换的手工流水及其完整账单组
     */
    public record Replacement(HoldingChange change, List<HoldingImportRow> rows) {
    }

    /**
     * 本组按品种归集的替换计划
     */
    public record ReplacementPlan(Map<String, List<Replacement>> byVariety) {

        /**
         * 是否没有任何需要执行的替换
         *
         * @return 没有替换返回 true
         */
        public boolean isEmpty() {
            return byVariety == null || byVariety.values().stream().allMatch(List::isEmpty);
        }
    }

    /**
     * 汇总候选搜索结果，incomplete 表示存在未能确认的候选
     */
    private record AggregateSearch(List<List<HoldingImportRow>> sets, boolean incomplete) {
    }

    /**
     * 回溯搜索的节点预算
     */
    private static final class SearchBudget {

        private int remaining;
        private boolean exhausted;

        /**
         * 建一个节点预算
         *
         * @param remaining 可用节点数
         */
        private SearchBudget(int remaining) {
            this.remaining = remaining;
        }
    }
}
