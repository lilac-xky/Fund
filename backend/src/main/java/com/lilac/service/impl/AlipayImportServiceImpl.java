package com.lilac.service.impl;

import com.lilac.adapter.alipay.AlipayBillParser;
import com.lilac.adapter.alipay.AlipayBillRow;
import com.lilac.adapter.alipay.AlipayFundClassifier;
import com.lilac.adapter.alipay.AlipayFundOrder;
import com.lilac.adapter.alipay.AlipayImportRow;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.adapter.alipay.FundNameMatcher;
import com.lilac.adapter.model.FundNetWorthPoint;
import com.lilac.domain.entity.FundCatalog;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.ledger.HoldingChangeClassifier;
import com.lilac.enums.AlipayAction;
import com.lilac.enums.DividendMethod;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.exception.BusinessException;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.AlipayImportService;
import com.lilac.service.FundCatalogService;
import com.lilac.service.FundNetWorthService;
import com.lilac.service.support.HoldingImportManualPurger;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 支付宝账单导入实现，解析后逐行匹配基金并去重，全程只读不写持仓
 */
@Slf4j
@Service
public class AlipayImportServiceImpl implements AlipayImportService {

    /**
     * 名称模糊匹配的候选上限，太多说明关键词太短
     */
    private static final int CANDIDATE_LIMIT = 8;

    /**
     * 同名候选数超过它就判为歧义，交人工选
     */
    private static final int AMBIGUOUS_THRESHOLD = 1;

    /**
     * 名称相似度下限，低于它不认为同一只基金；0.72 能容下「发起」「人民币」「波动→波」这类差异
     */
    private static final double SIMILAR_THRESHOLD = 0.72;

    /**
     * 字符覆盖率下限，用来兜住「南方红利低波」与「南方标普红利低波」这种中间插字的叫法
     */
    private static final double COVERAGE_THRESHOLD = 0.85;

    /**
     * 取成交净值日时向前回看的自然日数，覆盖长假与净值公布延迟
     */
    private static final int NET_WORTH_LOOKBACK_DAYS = 15;

    @Resource
    private AlipayBillParser alipayBillParser;

    @Resource
    private AlipayFundClassifier alipayFundClassifier;

    @Resource
    private FundNameMatcher fundNameMatcher;

    @Resource
    private FundCatalogService fundCatalogService;

    @Resource
    private VarietyMapper varietyMapper;

    @Resource
    private HoldingChangeMapper holdingChangeMapper;

    @Resource
    private HoldingChangeClassifier changeClassifier;

    @Resource
    private FundNetWorthService fundNetWorthService;

    @Resource
    private HoldingImportManualPurger manualPurger;

    /**
     * 解析账单并生成待确认清单，重复的交易号与退款行在这里被消掉
     *
     * @param bytes    账单文件字节
     * @param fileName 原始文件名，仅用于回显
     * @return 待确认行
     */
    @Override
    public List<AlipayImportRow> preview(byte[] bytes, String fileName) {
        List<AlipayBillRow> rows = alipayBillParser.parse(bytes);
        if (rows.isEmpty()) {
            throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR,
                    "账单里没有可识别的交易记录，确认导出的是「交易记录明细」而不是账单汇总");
        }
        List<AlipayFundOrder> orders = alipayFundClassifier.classify(rows);
        List<AlipayFundOrder> merged = dropRefunded(orders);
        // 库里已有的交易号，用来把「上次已经导过」的行直接标出来，不必等人工再点清理
        Set<String> imported = importedTradeNos();
        List<AlipayImportRow> result = new ArrayList<>();
        int seq = 0;
        for (AlipayFundOrder order : merged) {
            AlipayImportRow row = toRow(++seq, order);
            if (imported.contains(order.getTradeNo())) {
                row.setStatus("已导入");
                row.setReason("这笔交易号在库里已存在，上次已经导入过，跳过即可");
                row.setSelectable(Boolean.FALSE);
            }
            result.add(row);
        }
        markOrphans(result);
        markLedgerWarnings(result);
        markManualRecords(result);
        log.info("账单 {} 解析出 {} 条记录，去重抵消后剩 {} 条待确认", fileName, rows.size(),
                result.size());
        return result;
    }

    /**
     * 标出库里已有手工录入的基金：手工笔没有交易号，导入会重复计入，必须先决定是否替换
     *
     * @param rows 待确认行
     */
    private void markManualRecords(List<AlipayImportRow> rows) {
        Map<String, List<HoldingImportRow>> byKey = new LinkedHashMap<>();
        Map<HoldingImportRow, AlipayImportRow> originals = new java.util.IdentityHashMap<>();
        for (AlipayImportRow row : rows) {
            if (row.getVarietyKey() == null || !Boolean.TRUE.equals(row.getSelectable())) {
                continue;
            }
            HoldingImportRow requestRow = cn.hutool.core.bean.BeanUtil.copyProperties(row, HoldingImportRow.class);
            requestRow.setTradeDate(row.getTransferOutDate() == null ? row.getConfirmDate() : row.getTransferOutDate());
            byKey.computeIfAbsent(row.getVarietyKey(), ignored -> new ArrayList<>()).add(requestRow);
            originals.put(requestRow, row);
        }
        byKey.forEach((key, unit) -> manualPurger.matches(key, unit).forEach(match -> {
            AlipayImportRow.ManualReplaceCandidate candidate = manualCandidateOf(match);
            Set<HoldingImportRow> touched = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            match.candidateSets().forEach(set -> touched.addAll(set.rows()));
            for (HoldingImportRow requestRow : touched) {
                AlipayImportRow row = originals.get(requestRow);
                if (row == null) {
                    continue;
                }
                if (row.getManualReplaceCandidates() == null) {
                    row.setManualReplaceCandidates(new ArrayList<>());
                }
                if (row.getManualReplaceCandidates().stream()
                        .noneMatch(item -> candidate.getId().equals(item.getId()))) {
                    row.getManualReplaceCandidates().add(candidate);
                }
                row.setHasManualRecord(Boolean.TRUE);
                row.setManualAmount(row.getManualReplaceCandidates().stream()
                        .map(AlipayImportRow.ManualReplaceCandidate::getAmount)
                        .filter(java.util.Objects::nonNull)
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
                if (Boolean.TRUE.equals(match.ambiguous()) && match.reason() != null) {
                    row.setManualMatchReason(mergeReason(row.getManualMatchReason(), match.reason()));
                }
            }
        }));
    }

    /**
     * 合并同一行上的歧义说明，重复原因只保留一次
     *
     * @param existing 已有说明
     * @param reason   新增说明
     * @return 合并后的说明
     */
    private String mergeReason(String existing, String reason) {
        if (existing == null || existing.isBlank()) {
            return reason;
        }
        return existing.contains(reason) ? existing : existing + "；" + reason;
    }

    /**
     * 把一条手工候选转成预览明细，列出全部候选交易号与可整体确认的方案
     *
     * @param match 匹配结果
     * @return 候选明细
     */
    private AlipayImportRow.ManualReplaceCandidate manualCandidateOf(
            HoldingImportManualPurger.ManualMatch match) {
        HoldingChange change = match.change();
        AlipayImportRow.ManualReplaceCandidate candidate = new AlipayImportRow.ManualReplaceCandidate();
        candidate.setId(change.getId().toString());
        candidate.setRevision(manualPurger.revisionOf(change));
        candidate.setChangeType(change.getChangeType() == null ? null : change.getChangeType().name());
        candidate.setOpenDate(change.getOpenDate());
        candidate.setAmount(change.getShares() == null || change.getUnitPrice() == null ? null
                : change.getShares().multiply(change.getUnitPrice()).setScale(2, RoundingMode.HALF_UP));
        candidate.setImpact("替换时移除原手工份额 " + plain(change.getShares()) + " 份并按账单重新记账");
        candidate.setTradeNos(match.candidateSets().stream().flatMap(set -> set.tradeNos().stream())
                .distinct().toList());
        candidate.setCandidateSets(match.candidateSets().stream().map(set -> {
            AlipayImportRow.ManualCandidateSet item = new AlipayImportRow.ManualCandidateSet();
            item.setTradeNos(new ArrayList<>(set.tradeNos()));
            return item;
        }).toList());
        candidate.setAmbiguous(match.ambiguous());
        candidate.setReason(match.reason());
        return candidate;
    }

    /**
     * 标记账目风险：卖出金额大于买入金额、分红再投没留记录，这两类会让份额对不上
     *
     * <p>账单只有金额没有份额，卖出金额比买入还多只能说明中间有转账或分红再投没记进来。
     * 这不是导入能自动修的，必须在导入前提示使用者先补那一笔。</p>
     *
     * @param rows 待确认行
     */
    private void markLedgerWarnings(List<AlipayImportRow> rows) {
        Map<String, BigDecimal> inAmount = new LinkedHashMap<>();
        Map<String, BigDecimal> outAmount = new LinkedHashMap<>();
        for (AlipayImportRow row : rows) {
            if (row.getVarietyKey() == null || row.getAmount() == null) {
                continue;
            }
            if (AlipayAction.BUY.name().equals(row.getAction())
                    || AlipayAction.CONVERT_IN.name().equals(row.getAction())) {
                inAmount.merge(row.getVarietyKey(), row.getAmount(), BigDecimal::add);
            }
            if (AlipayAction.SELL.name().equals(row.getAction())
                    || AlipayAction.CONVERT.name().equals(row.getAction())) {
                outAmount.merge(row.getVarietyKey(), amountOutOf(row), BigDecimal::add);
            }
        }
        for (AlipayImportRow row : rows) {
            if (row.getVarietyKey() == null) {
                continue;
            }
            BigDecimal in = inAmount.getOrDefault(row.getVarietyKey(), BigDecimal.ZERO);
            BigDecimal out = outAmount.getOrDefault(row.getVarietyKey(), BigDecimal.ZERO);
            // 卖出远大于买入时只在该基金的卖出行上提示一次
            if (out.compareTo(in) > 0 && AlipayAction.SELL.name().equals(row.getAction())) {
                row.setLedgerWarning("这批账单里该基金累计卖出 " + plain(out) + " 元，大于累计买入 "
                        + plain(in) + " 元：" + "中间有转换转入或红利再投没记进来。"
                        + "请先在持仓页补录那一笔，否则这里的卖出会因为份额不够而整只基金被跳过");
                continue;
            }
            if (reinvestRisk(row)) {
                row.setLedgerWarning("该基金是红利再投，除息日会多出份额而账单里没有这一笔。"
                        + "若这笔卖出提示份额不足，请先按支付宝「记录详情」的份额补录分红再投");
            }
        }
    }

    /**
     * 取卖出侧实际动用的金额，转换转出按转出所得计
     *
     * @param row 待确认行
     * @return 金额
     */
    private BigDecimal amountOutOf(AlipayImportRow row) {
        BigDecimal outgoing = row.getTransferOutAmount();
        if (AlipayAction.CONVERT.name().equals(row.getAction()) && outgoing != null) {
            return outgoing;
        }
        return row.getAmount() == null ? BigDecimal.ZERO : row.getAmount();
    }

    /**
     * 判断该行是否落在「红利再投但账单无对应记录」的风险上
     *
     * @param row 待确认行
     * @return 有风险返回 true
     */
    private boolean reinvestRisk(AlipayImportRow row) {
        if (!AlipayAction.SELL.name().equals(row.getAction())
                && !AlipayAction.CONVERT.name().equals(row.getAction())) {
            return false;
        }
        Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, row.getVarietyKey()));
        return variety != null && variety.getDividendMethod() == DividendMethod.REINVEST;
    }

    /**
     * 标出「只有转入侧、没有转出侧」的转换，这类缺口只能人工补一笔转出
     *
     * <p>实测支付宝会漏掉转换的转出行（转入成功那条还在），此时转入侧单独入库会让份额虚高。</p>
     *
     * @param rows 待确认行
     */
    private void markOrphans(List<AlipayImportRow> rows) {
        Set<String> convertTrades = new HashSet<>();
        for (AlipayImportRow row : rows) {
            if (AlipayAction.CONVERT.name().equals(row.getAction())) {
                convertTrades.add(baseTradeNo(row.getTradeNo()));
            }
        }
        for (AlipayImportRow row : rows) {
            if (!AlipayAction.CONVERT_IN.name().equals(row.getAction())) {
                continue;
            }
            if (convertTrades.contains(baseTradeNo(row.getTradeNo()))) {
                continue;
            }
            // 转入侧通常是转换行派生出来的，走到这里说明源行本身就是「转入成功」那种写法
            row.setOrphanTransfer(Boolean.TRUE);
            row.setStatus("待补转出");
            row.setSelectable(Boolean.FALSE);
            row.setReason("账单里只有这笔转入，没有对应的转出行（支付宝侧缺失），"
                    + "请到「记录详情」查到转出份额与转出净值日后手工补录一笔转出，否则该基金份额会虚高");
        }
    }

    /**
     * 去掉 #IN 后缀取回原始交易号
     *
     * @param tradeNo 交易号
     * @return 原始交易号
     */
    private String baseTradeNo(String tradeNo) {
        if (tradeNo == null) {
            return "";
        }
        int index = tradeNo.indexOf(AlipayAction.CONVERT_IN_SUFFIX);
        return index > 0 ? tradeNo.substring(0, index) : tradeNo;
    }

    /**
     * 用同交易号的退款行冲销原动作，并去掉完全重复的行
     *
     * @param orders 识别结果
     * @return 抵消后的结果
     */
    private List<AlipayFundOrder> dropRefunded(List<AlipayFundOrder> orders) {
        // 同交易号只可能是买入卖出与它自己的退款，整组丢弃；转换找零的退款交易号不同，靠备注解析
        Map<String, List<AlipayFundOrder>> byTradeNo = new LinkedHashMap<>();
        for (AlipayFundOrder order : orders) {
            byTradeNo.computeIfAbsent(order.getTradeNo(), key -> new ArrayList<>()).add(order);
        }
        List<AlipayFundOrder> kept = new ArrayList<>();
        for (List<AlipayFundOrder> group : byTradeNo.values()) {
            boolean refunded = group.stream()
                    .anyMatch(item -> item.getAction() == AlipayAction.REFUND);
            if (refunded) {
                // 有退款就把整组拿掉：退了钱再记买入会让份额虚高
                continue;
            }
            // 同组内可能还有同名重复（导出重叠），按「动作 + 金额」再去一层
            Map<String, AlipayFundOrder> unique = new LinkedHashMap<>();
            for (AlipayFundOrder order : group) {
                String key = order.getAction() + "|" + order.getAmount() + "|"
                        + order.getFundName();
                unique.putIfAbsent(key, order);
            }
            kept.addAll(unique.values());
        }
        kept.sort((left, right) -> {
            if (left.getOrderTime() == null || right.getOrderTime() == null) {
                return 0;
            }
            return right.getOrderTime().compareTo(left.getOrderTime());
        });
        return kept;
    }

    /**
     * 把一条动作转成待确认行，含基金代码匹配结果
     *
     * @param seq   行内序号
     * @param order 动作
     * @return 待确认行
     */
    private AlipayImportRow toRow(int seq, AlipayFundOrder order) {
        AlipayImportRow row = new AlipayImportRow();
        row.setSeq(seq);
        row.setTradeNo(order.getTradeNo());
        row.setAction(order.getAction().name());
        row.setActionLabel(order.getAction().getLabel());
        row.setFundName(order.getFundName());
        row.setTargetFundName(order.getTargetFundName());
        row.setAmount(order.getAmount());
        if (order.getAction() == AlipayAction.CONVERT) {
            // 账单金额是「转入金额」，不是转出所得；转出侧要加回找零与赎回费
            BigDecimal refund = order.getRefundAmount();
            BigDecimal fee = order.getFeeAmount();
            row.setRefundAmount(refund);
            row.setFeeAmount(fee);
            row.setTransferInAmount(order.getAmount());
            row.setTransferOutAmount(plus(order.getAmount(), refund, fee));
        }
        row.setOrderDate(order.getOrderDate());
        row.setOrderTime(order.getOrderTime());
        row.setConfirmDate(order.getConfirmDate());
        row.setTransferOutDate(order.getConfirmDate());
        row.setTransferInDate(order.getTransferInDate());
        row.setFormRecognized(order.getAction() != AlipayAction.UNKNOWN);
        List<AlipayImportRow.Candidate> candidates = candidatesOf(order.getFundName());
        row.setCandidates(candidates);
        fillMatch(row, candidates);
        fillIdentity(row);
        if (order.getAction() == AlipayAction.CONVERT) {
            List<AlipayImportRow.Candidate> targets = candidatesOf(order.getTargetFundName());
            row.setTargetCandidates(targets);
        }
        row.setStatus(statusOf(row, order));
        row.setNeedsIdentity(needsIdentityOf(row, order));
        row.setReason(reasonOf(row, order, candidates));
        row.setSelectable(selectableOf(row));
        // 名称唯一命中且金额能整除当日净值时，免人工确认
        Boolean auto = autoConfirmable(row);
        row.setAutoConfirmed(auto);
        if (Boolean.TRUE.equals(auto)) {
            row.setReason("名称唯一命中且金额与当日净值完全吻合，可免确认：" + row.getReason());
        }
        return row;
    }

    /**
     * 把若干金额相加，null 当 0 处理
     *
     * @param base 基准金额
     * @param rest 其余金额
     * @return 合计
     */
    private BigDecimal plus(BigDecimal base, BigDecimal... rest) {
        BigDecimal total = base == null ? BigDecimal.ZERO : base;
        for (BigDecimal item : rest) {
            if (item != null) {
                total = total.add(item);
            }
        }
        return total;
    }

    /**
     * 按名称找候选：先精确、再在已注册品种里按相似度找、最后才到基金全集里模糊查
     *
     * @param fundName 基金名称
     * @return 候选列表
     */
    private List<AlipayImportRow.Candidate> candidatesOf(String fundName) {
        List<AlipayImportRow.Candidate> candidates = new ArrayList<>();
        if (fundName == null || fundName.isBlank()) {
            return candidates;
        }
        String target = fundNameMatcher.normalize(fundName);
        // 第一优先：已注册品种里名称归一化后完全相等，这是使用者实际持有的那只
        List<AlipayImportRow.Candidate> registeredHits = matchRegistered(target, 1.0);
        if (!registeredHits.isEmpty()) {
            return registeredHits;
        }
        // 第二优先：已注册品种里名称高度相似（蚂蚁叫全称、天天叫简称）
        List<AlipayImportRow.Candidate> similarHits = matchRegistered(target, SIMILAR_THRESHOLD);
        if (!similarHits.isEmpty()) {
            return similarHits;
        }
        // 第三优先：基金全集里的模糊查，仍然只认归一化后相等或高度相似
        List<AlipayImportRow.Candidate> catalogHits = matchCatalog(target);
        if (!catalogHits.isEmpty()) {
            return catalogHits;
        }
        // 都没命中时只给「不构成匹配」的参考候选，标记 similarity 为 null
        // 这类候选永远不能被自动选中，否则会把交易静默记到另一只基金上
        List<FundCatalog> loose = fundCatalogService.searchByName(fundName, CANDIDATE_LIMIT);
        Map<String, Variety> registered = registeredVarieties();
        for (FundCatalog catalog : loose) {
            AlipayImportRow.Candidate candidate = toCandidate(catalog,
                    registered.get(catalog.getFundCode()));
            candidate.setSimilarity(null);
            candidates.add(candidate);
        }
        return candidates;
    }

    /**
     * 在已注册品种里按相似度找，已注册的优先是因为它就是使用者持有的那只
     *
     * @param target    归一化后的目标名称
     * @param threshold 相似度下限，1.0 表示完全相等
     * @return 候选列表
     */
    private List<AlipayImportRow.Candidate> matchRegistered(String target, double threshold) {
        List<AlipayImportRow.Candidate> hits = new ArrayList<>();
        for (Variety variety : varietyMapper.selectListByQuery(QueryWrapper.create())) {
            if (variety.getVarietyCode() == null || variety.getVarietyName() == null) {
                continue;
            }
            String normalized = fundNameMatcher.normalize(variety.getVarietyName());
            // 公司前缀与份额类别都要对得上，避免「中银稳健增利」错配到「浦银稳健增利」
            if (!fundNameMatcher.plausiblySame(target, normalized)) {
                continue;
            }
            double score = fundNameMatcher.similarity(target, normalized);
            if (score < threshold) {
                continue;
            }
            AlipayImportRow.Candidate candidate = new AlipayImportRow.Candidate();
            candidate.setFundCode(variety.getVarietyCode());
            candidate.setFundName(variety.getVarietyName());
            candidate.setRegistered(Boolean.TRUE);
            candidate.setVarietyKey(variety.getVarietyKey());
            candidate.setSimilarity(round(score));
            hits.add(candidate);
        }
        // 相似度高的排前面，同分时按代码升序保证结果稳定
        hits.sort(Comparator.comparing(AlipayImportRow.Candidate::getSimilarity).reversed()
                .thenComparing(AlipayImportRow.Candidate::getFundCode));
        return hits;
    }

    /**
     * 到基金全集里按相似度找，命中不到时才由调用方退回模糊查
     *
     * @param target 归一化后的目标名称
     * @return 候选列表
     */
    private List<AlipayImportRow.Candidate> matchCatalog(String target) {
        Map<String, Variety> registered = registeredVarieties();
        List<AlipayImportRow.Candidate> hits = new ArrayList<>();
        for (FundCatalog catalog : catalogCandidates(target)) {
            if (catalog.getFundName() == null) {
                continue;
            }
            String normalized = fundNameMatcher.normalize(catalog.getFundName());
            if (!fundNameMatcher.plausiblySame(target, normalized)) {
                continue;
            }
            double score = fundNameMatcher.similarity(target, normalized);
            // 账单用简称（博时黄金）对全集全称（博时黄金ETF联接C）时相似度只有 0.57，
            // 但前缀或共同词干是可靠信号，这类也要收进候选，否则使用者看不到任何代码
            boolean loose = fundNameMatcher.prefixOf(target, normalized)
                    || fundNameMatcher.sharedStem(target, normalized);
            if (!loose && score < SIMILAR_THRESHOLD) {
                continue;
            }
            AlipayImportRow.Candidate candidate = toCandidate(catalog,
                    registered.get(catalog.getFundCode()));
            candidate.setSimilarity(round(score));
            hits.add(candidate);
        }
        hits.sort(Comparator.comparing(AlipayImportRow.Candidate::getSimilarity).reversed()
                .thenComparing(AlipayImportRow.Candidate::getFundCode));
        return hits;
    }

    /**
     * 取参与比对的候选全集行
     *
     * <p>账单「南方红利低波50ETF联接C」与全集「南方标普红利低波50ETF联接C」中间多了「标普」，
     * SQL 的 LIKE 要求连续子串，这类名字查不出来，故先按关键词查一轮，再用字符覆盖率本地补一轮。</p>
     *
     * @param target 归一化后的目标名称
     * @return 候选全集行
     */
    private List<FundCatalog> catalogCandidates(String target) {
        List<FundCatalog> result = new ArrayList<>();
        for (FundCatalog catalog : fundCatalogService.listAllNames()) {
            if (catalog.getFundName() == null) {
                continue;
            }
            String normalized = fundNameMatcher.normalize(catalog.getFundName());
            // 前缀与共同词干都是简称对全称的可靠信号，优先放行，不受覆盖率门槛限制
            if (fundNameMatcher.prefixOf(target, normalized)
                    || fundNameMatcher.sharedStem(target, normalized)
                    || fundNameMatcher.covers(target, normalized, COVERAGE_THRESHOLD)) {
                result.add(catalog);
            }
        }
        return result;
    }

    /**
     * 全集行转候选，顺带标出是否已注册
     *
     * @param catalog  全集行
     * @param variety  已注册品种，未注册为 null
     * @return 候选
     */
    private AlipayImportRow.Candidate toCandidate(FundCatalog catalog, Variety variety) {
        AlipayImportRow.Candidate candidate = new AlipayImportRow.Candidate();
        candidate.setFundCode(catalog.getFundCode());
        candidate.setFundName(catalog.getFundName());
        candidate.setFundType(catalog.getFundType());
        candidate.setRegistered(variety != null);
        candidate.setVarietyKey(variety == null ? null : variety.getVarietyKey());
        return candidate;
    }

    /**
     * 相似度保留两位小数，前端展示用
     *
     * @param score 原始相似度
     * @return 保留两位的值
     */
    private Double round(double score) {
        return Math.round(score * 100) / 100.0;
    }

    /**
     * 金额转成不带多余零的文本，用于拼说明文案
     *
     * @param amount 金额
     * @return 文本，为空时返回 0
     */
    private String plain(BigDecimal amount) {
        return amount == null ? "0" : amount.stripTrailingZeros().toPlainString();
    }

    /**
     * 取库里已有变动记录上的交易号，用于跨次导入去重
     *
     * @return 交易号集合
     */
    private Set<String> importedTradeNos() {
        Set<String> set = new HashSet<>();
        List<HoldingChange> all = holdingChangeMapper.selectListByQuery(QueryWrapper.create());
        if (all.isEmpty()) {
            return set;
        }
        for (HoldingChangeClassifier.ResolvedChange item : changeClassifier.resolve(all)) {
            HoldingChange change = item.change();
            if (!item.isEffectiveTrade()) {
                continue;
            }
            if (change.getTradeNo() != null && !change.getTradeNo().isBlank()) {
                set.add(change.getTradeNo());
            }
        }
        return set;
    }

    /**
     * 已注册品种按 6 位代码建索引，用于判断候选能否直接落库
     *
     * @return 代码到品种
     */
    private Map<String, Variety> registeredVarieties() {
        Map<String, Variety> map = new HashMap<>();
        for (Variety variety : varietyMapper.selectListByQuery(QueryWrapper.create())) {
            if (variety.getVarietyCode() != null) {
                map.putIfAbsent(variety.getVarietyCode(), variety);
            }
        }
        return map;
    }

    /**
     * 把已注册品种的名称与确认状态回填到行上，让人看到「识别出来的是哪一只」
     *
     * @param row 待确认行
     */
    private void fillIdentity(AlipayImportRow row) {
        if (row.getVarietyKey() == null) {
            row.setIdentityConfirmed(Boolean.FALSE);
            // 没匹配上时把账单名放进「识别为」的位置，至少让人知道这一行是哪只基金
            row.setVarietyName(row.getFundName());
            return;
        }
        Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, row.getVarietyKey()));
        if (variety == null) {
            row.setIdentityConfirmed(Boolean.FALSE);
            return;
        }
        row.setVarietyName(variety.getVarietyName());
        row.setVarietyType(variety.getVarietyType() == null
                ? null : variety.getVarietyType().name());
        row.setIdentityConfirmed(Boolean.TRUE.equals(variety.getConfirmed()));
    }

    /**
     * 判断该行是否必须由使用者先确认身份才能导入
     *
     * <p>两种情形要确认：一是命中了品种但该品种未确认（例如转换转入了一只从没持有过的基金）；
     * 二是还没匹配到唯一品种（待选择、未匹配），这时要先在身份栏里选定代码。
     * 分红与未识别形态不写持仓，不参与。</p>
     *
     * @param row   待确认行
     * @param order 动作
     * @return 需要确认返回 true
     */
    private Boolean needsIdentityOf(AlipayImportRow row, AlipayFundOrder order) {
        if (order.getAction() == AlipayAction.CASH_DIVIDEND
                || order.getAction() == AlipayAction.UNKNOWN) {
            return Boolean.FALSE;
        }
        // 尚未匹配到任何基金：属于「待选择」或「查不到」，同样要在身份栏里定下来
        if (row.getVarietyKey() == null) {
            return Boolean.TRUE;
        }
        return !Boolean.TRUE.equals(row.getIdentityConfirmed());
    }

    /**
     * 命中唯一候选时把代码与品种主键填进行，多个候选留给人工
     *
     * @param row        待确认行
     * @param candidates 候选
     */
    private void fillMatch(AlipayImportRow row, List<AlipayImportRow.Candidate> candidates) {
        if (candidates.size() != AMBIGUOUS_THRESHOLD) {
            return;
        }
        AlipayImportRow.Candidate only = candidates.get(0);
        // similarity 为 null 表示只是模糊查给的参考，不构成匹配，绝不自动填
        if (only.getSimilarity() == null) {
            return;
        }
        row.setFundCode(only.getFundCode());
        row.setVarietyKey(only.getVarietyKey());
    }

    /**
     * 判定行状态：已注册且能落库的可导入，转换行必须人工补信息
     *
     * @param row   待确认行
     * @param order 动作
     * @return 状态
     */
    private String statusOf(AlipayImportRow row, AlipayFundOrder order) {
        if (order.getAction() == AlipayAction.UNKNOWN) {
            return "未识别";
        }
        // 现金分红只留档、不写持仓，单独给状态，避免被自动勾选后提交失败
        if (order.getAction() == AlipayAction.CASH_DIVIDEND) {
            return "仅留档";
        }
        if (row.getCandidates().isEmpty()) {
            return "未匹配";
        }
        // 只有参考候选（相似度为 null）说明没有真正匹配上，也按未匹配处理
        if (row.getCandidates().size() == AMBIGUOUS_THRESHOLD
                && row.getCandidates().get(0).getSimilarity() == null) {
            return "未匹配";
        }
        // 只有一个候选且已注册才可直接导入，其余都要人确认
        if (row.getCandidates().size() > AMBIGUOUS_THRESHOLD) {
            return "待选择";
        }
        // 转换行不用再人工补份额：转出金额由账单净额加找零加手续费算出，份额后端按确认日净值反推
        return row.getVarietyKey() != null ? "可导入" : "待注册";
    }

    /**
     * 拼状态说明，把需要人工处理的原因写清楚
     *
     * @param row        待确认行
     * @param order      动作
     * @param candidates 候选
     * @return 说明
     */
    private String reasonOf(AlipayImportRow row, AlipayFundOrder order,
                            List<AlipayImportRow.Candidate> candidates) {
        if (order.getAction() == AlipayAction.UNKNOWN) {
            return "商品名称里没有识别到买入、卖出、分红或转换，请手工处理；商品名原文：「"
                    + order.getProductName() + "」";
        }
        if (order.getAction() == AlipayAction.CONVERT) {
            BigDecimal refund = order.getRefundAmount();
            BigDecimal fee = order.getFeeAmount();
            StringBuilder text = new StringBuilder("转换转出：账单金额 ").append(plain(order.getAmount()));
            if (refund != null && refund.signum() > 0) {
                text.append(" 元，另有 ").append(plain(refund)).append(" 元找零退回余额宝");
            }
            if (fee != null && fee.signum() > 0) {
                text.append("，赎回费 ").append(plain(fee)).append(" 元");
            } else {
                text.append("；账单没有手续费列，若这笔有赎回费请到支付宝「记录详情」核对，否则转出份额会偏少");
            }
            text.append("。转出按账单金额加找零加手续费计，共 ").append(plain(row.getTransferOutAmount()))
                    .append(" 元；转出净值日 ").append(order.getConfirmDate())
                    .append("，转入净值日 ").append(order.getTransferInDate())
                    .append("（比转出晚一个交易日）");
            return text.toString();
        }
        // 分红与转换转入不需要选基金，说明要排在「查不到基金」之前，否则会被误报成未匹配
        if (order.getAction() == AlipayAction.CASH_DIVIDEND) {
            return "现金分红只留档核对，不计入持仓与收益，避免与系统自动推算的除息重复";
        }
        if (order.getAction() == AlipayAction.CONVERT_IN) {
            return "由「" + order.getNote() + "」；金额按转入净值日 " + order.getConfirmDate()
                    + " 折算份额，与买入同口径";
        }
        if (candidates.isEmpty()) {
            return "基金全集里没查到「" + order.getFundName() + "」，请先同步基金全集或手工指定代码";
        }
        // 只有一个候选但相似度为 null，说明只是模糊查给的参考，不是匹配结果
        if (candidates.size() == AMBIGUOUS_THRESHOLD && candidates.get(0).getSimilarity() == null) {
            String guess = candidates.get(0).getFundName();
            return "基金全集里没有与「" + order.getFundName() + "」相符的基金"
                    + (guess == null ? "" : "（下面这只只是名字相近的参考，公司或份额类别并不一致：" + guess + "）")
                    + "，请不要按它导入，请核对代码后手工指定";
        }
        if (candidates.size() > AMBIGUOUS_THRESHOLD) {
            return "名称相似的有 " + candidates.size() + " 只，请选定具体那一个";
        }
        if (row.getVarietyKey() == null) {
            return "该基金还没注册，导入前需先在持仓页确认身份";
        }
        // 蚂蚁财富用全称、天天基金用简称，两边叫法不同时要说清是按什么对上的
        String matched = candidates.get(0).getFundName();
        StringBuilder text = new StringBuilder();
        if (matched != null && !matched.equals(order.getFundName())) {
            Double score = candidates.get(0).getSimilarity();
            text.append("按名称相似度 ").append(score == null ? "1" : score).append(" 对到「")
                    .append(matched).append("」（账单写的是「").append(order.getFundName())
                    .append("」），确认无误再导入；");
        }
        text.append("成交净值日 ").append(order.getConfirmDate()).append("（下单日 ")
                .append(order.getOrderDate()).append("，按 15:00 与交易日历换算）");
        return text.toString();
    }

    /**
     * 是否默认勾选：能直接落库的才默认选上，其余留给人处理
     *
     * @param row 待确认行
     * @return 可勾选返回 true
     */
    private Boolean selectableOf(AlipayImportRow row) {
        // 待确认身份的行不能勾选，否则提交时才失败，等于让人白做一遍
        if (Boolean.TRUE.equals(row.getNeedsIdentity())) {
            return Boolean.FALSE;
        }
        return "可导入".equals(row.getStatus()) && row.getAmount() != null;
    }

    /**
     * 判定某行能否免人工确认：名称唯一命中已注册品种，且金额能整除当日净值到分
     *
     * <p>两个条件都满足才免确认。只满足一个时仍要人看一眼：名称相似可能对错份额类别，
     * 金额除不尽说明当天不是这个净值日。</p>
     *
     * @param row 待确认行
     * @return 免确认返回 true
     */
    @Override
    public Boolean autoConfirmable(AlipayImportRow row) {
        if (row == null || row.getVarietyKey() == null || row.getAmount() == null
                || row.getAmount().signum() <= 0) {
            return Boolean.FALSE;
        }
        // 名称必须唯一命中，多个候选一律留给人选
        if (row.getCandidates() == null || row.getCandidates().size() != AMBIGUOUS_THRESHOLD) {
            return Boolean.FALSE;
        }
        AlipayImportRow.Candidate only = row.getCandidates().get(0);
        if (!Boolean.TRUE.equals(only.getRegistered())) {
            return Boolean.FALSE;
        }
        LocalDate date = row.getConfirmDate();
        if (date == null) {
            return Boolean.FALSE;
        }
        String code = only.getFundCode();
        if (code == null || code.isBlank()) {
            return Boolean.FALSE;
        }
        FundNetWorthPoint point = netWorthOn(date, code);
        if (point == null || point.getUnitNetWorth() == null
                || point.getUnitNetWorth().signum() <= 0) {
            return Boolean.FALSE;
        }
        // 金额按该净值折份额后，回乘金额必须与账单一致到分
        BigDecimal shares = row.getAmount().divide(point.getUnitNetWorth(), 2, RoundingMode.HALF_UP);
        BigDecimal back = shares.multiply(point.getUnitNetWorth())
                .setScale(2, RoundingMode.HALF_UP);
        return back.subtract(row.getAmount()).abs().compareTo(new BigDecimal("0.01")) <= 0;
    }

    /**
     * 取指定日期当日或之前最近的净值点
     *
     * @param date 成交净值日
     * @param code 6 位基金代码
     * @return 净值点，取不到返回 null
     */
    private FundNetWorthPoint netWorthOn(LocalDate date, String code) {
        // 净值服务缺失时只是不能免确认，不该让整个预览失败
        if (fundNetWorthService == null) {
            return null;
        }
        List<FundNetWorthPoint> points = fundNetWorthService.listRange(code,
                date.minusDays(NET_WORTH_LOOKBACK_DAYS), date);
        return points.isEmpty() ? null : points.get(points.size() - 1);
    }
}
