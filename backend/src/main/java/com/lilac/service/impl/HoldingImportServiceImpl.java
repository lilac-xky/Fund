package com.lilac.service.impl;

import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingImportRequest;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.ledger.HoldingLedgerReplayer;
import com.lilac.domain.vo.HoldingImportResultVO;
import com.lilac.engine.EstimateCacheInvalidator;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.exception.BusinessException;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundNetWorthService;
import com.lilac.service.FundSnapshotService;
import com.lilac.service.HoldingImportService;
import com.lilac.service.HoldingService;
import com.lilac.utils.ThrowUtils;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 账单批量导入实现，按基金分组各走一个事务，某只基金的数据不合只跳过它自己
 */
@Slf4j
@Service
public class HoldingImportServiceImpl implements HoldingImportService {

    /**
     * 同一成交日内先建仓后扣减，转换转入必须先于转出落地
     */
    private static final Map<String, Integer> ACTION_ORDER = Map.of(
            "BUY", 0,
            "CONVERT_IN", 0,
            "CONVERT", 1,
            "SELL", 1);

    /**
     * 转换转入侧的留痕后缀，配对两侧时用
     */
    private static final String CONVERT_IN_SUFFIX = "#IN";

    /**
     * 金额比较的小数位，账单金额到分
     */
    private static final int MONEY_SCALE = 2;

    @Resource
    private HoldingService holdingService;

    @Resource
    private VarietyMapper varietyMapper;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Resource
    private FundSnapshotService fundSnapshotService;

    @Resource
    private FundNetWorthService fundNetWorthService;

    @Resource
    private HoldingChangeMapper holdingChangeMapper;

    @Resource
    private HoldingLedgerReplayer ledgerReplayer;

    @Resource
    private EstimateCacheInvalidator estimateCacheInvalidator;

    /**
     * 整批导入：先按基金分组，每组一个事务，失败只跳过该组，其余照常写入
     *
     * @param request 批量导入请求
     * @return 导入结果
     */
    @Override
    public HoldingImportResultVO importBatch(HoldingImportRequest request) {
        ThrowUtils.throwIf(request == null || request.getRows() == null || request.getRows().isEmpty(),
                HttpsCodeEnum.PARAMS_ERROR, "没有可导入的行");
        // 先把这批涉及但没有净值的基金补拉一遍，再进事务
        preloadNetWorth(request.getRows());
        List<HoldingImportRow> rows = sortForReplay(request.getRows());
        Map<String, String> nameByKey = varietyNames(rows);
        // 行对象本身带 equals，按引用记账才能区分内容相同的两行
        Map<HoldingImportRow, String> failureByRow = new IdentityHashMap<>();
        Set<HoldingImportRow> written = Collections.newSetFromMap(new IdentityHashMap<HoldingImportRow, Boolean>());
        List<String> skippedFunds = new ArrayList<>();
        int imported = 0;
        for (List<HoldingImportRow> unit : groupByFund(rows)) {
            String label = labelOf(unit, nameByKey);
            String failure;
            try {
                failure = transactionTemplate.execute(status -> {
                    // 账单写入或清理重叠手工记录都会改变预估范围
                    estimateCacheInvalidator.invalidateAfterCommit();
                    // 以账单为准时先清掉该基金的手工记录，否则聚合笔与明细笔会重复计入
                    if (Boolean.TRUE.equals(request.getReplaceManual())) {
                        purgeManualChanges(unit);
                    }
                    return applyUnit(unit);
                });
            } catch (RuntimeException e) {
                // 这一组的写入已整体回滚，只跳过它自己，其他基金继续
                log.warn("账单导入第 {} 只基金回滚：{}", label, e.getMessage(), e);
                failure = reasonOf(e);
            }
            if (failure == null) {
                imported += unit.size();
                written.addAll(unit);
                continue;
            }
            skippedFunds.add(label);
            for (HoldingImportRow row : unit) {
                failureByRow.put(row, failure);
            }
        }
        List<HoldingImportResultVO.Row> results = new ArrayList<>();
        for (HoldingImportRow row : rows) {
            results.add(written.contains(row) ? successRow(row, nameByKey)
                    : failureRow(row, nameByKey, failureByRow.getOrDefault(row, "本组未写入")));
        }
        HoldingImportResultVO vo = new HoldingImportResultVO();
        vo.setImportedCount(imported);
        vo.setSkippedCount(results.size() - imported);
        vo.setRows(results);
        vo.setNote(noteOf(imported, skippedFunds));
        log.info("账单批量导入完成，写入 {} 行，跳过基金 {}", imported, skippedFunds);
        return vo;
    }

    /**
     * 删掉该组基金的手工录入流水，只留带交易号的导入记录
     *
     * <p>手工录入的是聚合笔、账单是明细笔，两者没有交易号可配对；不先清掉，同一笔钱会记两遍。
     * 审计说明行不参与回放，保持不动以免历史断档。</p>
     *
     * @param unit 同一只基金（或一对转换基金）的全部行
     */
    /**
     * 删掉该组基金里与账单重叠的手工流水，保留账单覆盖不到的补录
     *
     * <p>手工录入没有交易号，与账单明细无法配对；但账单里没有的补录（分红再投、转换转入、
     * 理财筛漏掉的记录）也不能一起删，否则份额会凭空少一块。</p>
     *
     * @param unit 同一只基金（或一对转换基金）的全部行
     */
    private void purgeManualChanges(List<HoldingImportRow> unit) {
        Map<String, List<HoldingImportRow>> byKey = new LinkedHashMap<>();
        for (HoldingImportRow row : unit) {
            if (row.getVarietyKey() != null) {
                byKey.computeIfAbsent(row.getVarietyKey(), key -> new ArrayList<>()).add(row);
            }
        }
        for (Map.Entry<String, List<HoldingImportRow>> entry : byKey.entrySet()) {
            String key = entry.getKey();
            List<HoldingChange> manual = new ArrayList<>();
            for (HoldingChange change : holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                    .eq(HoldingChange::getVarietyKey, key))) {
                boolean noTradeNo = change.getTradeNo() == null || change.getTradeNo().isBlank();
                if (noTradeNo && !isAuditNote(change.getNote())) {
                    manual.add(change);
                }
            }
            if (manual.isEmpty()) {
                continue;
            }
            List<HoldingChange> overlapped = overlappedWith(manual, entry.getValue());
            for (HoldingChange change : overlapped) {
                holdingChangeMapper.deleteById(change.getId());
            }
            if (!overlapped.isEmpty()) {
                // 流水变了，批次要按剩下的账本重放回去
                ledgerReplayer.rebuildOrFail(key);
            }
            log.info("以账单为准 key={} 清除重叠手工流水 {} 条，保留补录 {} 条", key,
                    overlapped.size(), manual.size() - overlapped.size());
        }
    }

    /**
     * 从手工流水里挑出与账单重叠的那些：按基金核对总额，账单覆盖到的部分才删
     *
     * <p>手工录的是聚合笔（一笔 30 元），账单是明细笔（20 + 10 两笔），逐行按金额对不上。
     * 所以按方向汇总比较总额：账单买入了多少，就只清除等额的手工买入，多出来的手工补录
     * （分红再投、转换转入、理财筛漏掉的记录）一律保留。</p>
     *
     * @param manual 该基金的手工流水
     * @param rows   账单里该基金的行
     * @return 与账单重叠的手工流水
     */
    private List<HoldingChange> overlappedWith(List<HoldingChange> manual, List<HoldingImportRow> rows) {
        BigDecimal billBuyByDate = BigDecimal.ZERO;
        BigDecimal billSellByDate = BigDecimal.ZERO;
        for (HoldingImportRow row : rows) {
            BigDecimal amount = billAmountOf(row);
            if (amount.signum() <= 0) {
                continue;
            }
            String action = row.getAction() == null ? "" : row.getAction().toUpperCase();
            if ("SELL".equals(action) || "CONVERT".equals(action)) {
                billSellByDate = billSellByDate.add(amount);
            } else {
                billBuyByDate = billBuyByDate.add(amount);
            }
        }
        BigDecimal billBuy = billBuyByDate;
        BigDecimal billSell = billSellByDate;

        // 按「与账单交易日最近」排序：聚合成一笔的手工记录，日期通常落在其中某笔明细上
        List<HoldingImportRow> ordered = new ArrayList<>(rows);
        List<HoldingChange> candidates = new ArrayList<>();
        for (HoldingChange change : manual) {
            if (!backfillOnly(change)) {
                candidates.add(change);
            }
        }
        candidates.sort(Comparator.comparing(
                (HoldingChange change) -> distanceToBill(change, ordered))
                .thenComparing(HoldingChange::getId));

        List<HoldingChange> overlapped = new ArrayList<>();
        for (HoldingChange change : candidates) {
            BigDecimal amount = amountOf(change);
            if (amount.signum() <= 0) {
                continue;
            }
            if (change.getChangeType() == HoldingChangeType.BUY) {
                // 账单买入额度够覆盖这一笔才删；不够说明是账单之外的补录，留着
                if (billBuy.compareTo(amount) >= 0) {
                    overlapped.add(change);
                    billBuy = billBuy.subtract(amount);
                }
                continue;
            }
            if (billSell.compareTo(amount) >= 0) {
                overlapped.add(change);
                billSell = billSell.subtract(amount);
            }
        }
        return overlapped;
    }

    /**
     * 算手工流水与最近一笔账单交易相隔的天数，越小说明越可能是同一笔
     *
     * @param change 手工流水
     * @param rows   账单行
     * @return 最近距离天数，没有可比日期时给一个很大的值
     */
    private long distanceToBill(HoldingChange change, List<HoldingImportRow> rows) {
        if (change.getOpenDate() == null) {
            return Long.MAX_VALUE;
        }
        long best = Long.MAX_VALUE;
        for (HoldingImportRow row : rows) {
            if (row.getTradeDate() == null) {
                continue;
            }
            long days = Math.abs(row.getTradeDate().toEpochDay() - change.getOpenDate().toEpochDay());
            best = Math.min(best, days);
        }
        return best;
    }

    /**
     * 判断某条手工流水是否为账单里不可能有的补录
     *
     * <p>转换转入、红利再投、现金分红这几类在「买入/卖出」账单里没有对应记录，
     * 无论总额多少都必须保留，否则份额会凭空少一块。</p>
     *
     * @param change 手工流水
     * @return 属于补录返回 true
     */
    private boolean backfillOnly(HoldingChange change) {
        String note = change.getNote();
        if (note == null) {
            return false;
        }
        return note.contains("基金转换转入") || note.contains("红利再投") || note.contains("分红再投");
    }

    /**
     * 取一条账单行的金额：手填份额时按份额乘净值算
     *
     * @param row 账单行
     * @return 金额，算不出时返回 0
     */
    private BigDecimal billAmountOf(HoldingImportRow row) {
        if (row.getAmount() != null && row.getAmount().signum() > 0) {
            return row.getAmount();
        }
        if (row.getShares() != null && row.getUnitPrice() != null) {
            return row.getShares().multiply(row.getUnitPrice())
                    .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        }
        return BigDecimal.ZERO;
    }

    /**
     * 取手工流水的金额，元
     *
     * @param change 流水
     * @return 金额，缺字段时返回 0
     */
    private BigDecimal amountOf(HoldingChange change) {
        if (change.getShares() == null || change.getUnitPrice() == null) {
            return BigDecimal.ZERO;
        }
        return change.getShares().multiply(change.getUnitPrice())
                .setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * 判断备注是否为系统自动生成的审计说明行
     *
     * @param note 备注
     * @return 审计说明返回 true
     */
    private boolean isAuditNote(String note) {
        if (note == null) {
            return false;
        }
        return note.startsWith("更正批次") || note.startsWith("更正卖出记录")
                || note.startsWith("撤销录入错误的批次");
    }

    /**
     * 拼整体说明：成功的条数与被跳过的那几只基金及原因都要讲清楚
     *
     * @param imported     写入条数
     * @param skippedFunds 被跳过的基金名
     * @return 说明
     */
    private String noteOf(int imported, List<String> skippedFunds) {
        if (skippedFunds.isEmpty()) {
            return "已导入 " + imported + " 条，整批全部写入";
        }
        if (imported == 0) {
            return "没有可写入的基金，以下基金因数据不合被跳过：" + String.join("、", skippedFunds);
        }
        return "已导入 " + imported + " 条；以下基金因数据不合被跳过（其余基金已正常写入）："
                + String.join("、", skippedFunds);
    }

    /**
     * 跑完一组基金的写入，首个失败的行抛出异常让本组回滚
     *
     * @param unit 同一只基金（或一对转换基金）的全部行
     * @return 失败原因，全部写入时返回 null
     */
    private String applyUnit(List<HoldingImportRow> unit) {
        for (HoldingImportRow row : unit) {
            apply(row);
        }
        return null;
    }

    /**
     * 事务外预热净值：导入按金额折算份额依赖它，而净值此前只在加持仓时才拉
     *
     * @param rows 待导入行
     */
    private void preloadNetWorth(List<HoldingImportRow> rows) {
        Map<String, LocalDate> earliestByCode = new HashMap<>();
        for (HoldingImportRow row : rows) {
            if (row.getTradeDate() == null || row.getVarietyKey() == null) {
                continue;
            }
            Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                    .eq(Variety::getVarietyKey, row.getVarietyKey()));
            if (variety == null || variety.getVarietyCode() == null) {
                continue;
            }
            String code = variety.getVarietyCode();
            LocalDate current = earliestByCode.get(code);
            // 卖出要反解成交净值日，多看几天；买入只需覆盖建仓日
            LocalDate from = "SELL".equalsIgnoreCase(row.getAction()) ? row.getTradeDate().minusDays(10)
                    : row.getTradeDate();
            if (current == null || from.isBefore(current)) {
                earliestByCode.put(code, from);
            }
        }
        for (Map.Entry<String, LocalDate> entry : earliestByCode.entrySet()) {
            String code = entry.getKey();
            LocalDate needFrom = entry.getValue();
            LocalDate haveFrom = fundNetWorthService.earliestDate(code);
            if (haveFrom != null && !haveFrom.isAfter(needFrom)) {
                continue;
            }
            try {
                int added = fundSnapshotService.refreshNetWorth(code);
                log.info("导入前补拉净值 code={} 需要 {} 起，新增 {} 条", code, needFrom, added);
            } catch (RuntimeException e) {
                // 拉不到不该拦住导入，后面的行会给出「缺净值」的可读原因
                log.warn("导入前补拉净值失败 code={}：{}", code, e.getMessage());
            }
        }
    }

    /**
     * 按基金把行分组，转换的转出与转入两侧算作同一组，一起成功或一起跳过
     *
     * @param rows 已排序的行
     * @return 分组结果，组内保持排序后的顺序
     */
    private List<List<HoldingImportRow>> groupByFund(List<HoldingImportRow> rows) {
        // 转换两侧是同一笔操作的两半，任一侧失败整笔都不可信，必须并成一组
        Map<String, String> parent = new HashMap<>();
        Map<String, String> convertPair = new HashMap<>();
        for (HoldingImportRow row : rows) {
            if (row.getVarietyKey() == null) {
                continue;
            }
            parent.putIfAbsent(row.getVarietyKey(), row.getVarietyKey());
        }
        for (HoldingImportRow row : rows) {
            String action = row.getAction() == null ? "" : row.getAction().toUpperCase();
            if (!"CONVERT".equals(action) && !"CONVERT_IN".equals(action)) {
                continue;
            }
            String base = baseTradeNo(row.getTradeNo());
            if (base == null || base.isBlank() || row.getVarietyKey() == null) {
                continue;
            }
            String other = convertPair.get(base);
            if (other == null) {
                convertPair.put(base, row.getVarietyKey());
                continue;
            }
            union(parent, other, row.getVarietyKey());
        }
        Map<String, List<HoldingImportRow>> grouped = new LinkedHashMap<>();
        for (HoldingImportRow row : rows) {
            String key = row.getVarietyKey() == null ? "?" + row.getSeq() : find(parent, row.getVarietyKey());
            grouped.computeIfAbsent(key, item -> new ArrayList<>()).add(row);
        }
        return new ArrayList<>(grouped.values());
    }

    /**
     * 取交易号的主体，去掉转换转入侧的 #IN 后缀
     *
     * @param tradeNo 交易号
     * @return 主体交易号
     */
    private String baseTradeNo(String tradeNo) {
        if (tradeNo == null) {
            return "";
        }
        int index = tradeNo.indexOf(CONVERT_IN_SUFFIX);
        return index > 0 ? tradeNo.substring(0, index) : tradeNo.strip();
    }

    /**
     * 并查集查找根，带路径压缩
     *
     * @param parent 父指针表
     * @param key    键
     * @return 根
     */
    private String find(Map<String, String> parent, String key) {
        String root = key;
        while (parent.containsKey(root) && !parent.get(root).equals(root)) {
            root = parent.get(root);
        }
        String cursor = key;
        while (parent.containsKey(cursor) && !cursor.equals(root)) {
            String next = parent.get(cursor);
            parent.put(cursor, root);
            cursor = next;
        }
        return root;
    }

    /**
     * 合并两个品种所在的分组
     *
     * @param parent 父指针表
     * @param left   品种一
     * @param right  品种二
     */
    private void union(Map<String, String> parent, String left, String right) {
        String leftRoot = find(parent, left);
        String rightRoot = find(parent, right);
        if (!leftRoot.equals(rightRoot)) {
            parent.put(rightRoot, leftRoot);
        }
    }

    /**
     * 取一组基金的展示名，多只时用「A → B」表示一次转换
     *
     * @param unit      一组行
     * @param nameByKey 品种主键到名称
     * @return 展示名
     */
    private String labelOf(List<HoldingImportRow> unit, Map<String, String> nameByKey) {
        Set<String> names = new LinkedHashSet<>();
        for (HoldingImportRow row : unit) {
            String name = nameByKey.get(row.getVarietyKey());
            names.add(name == null ? "未识别基金" : name);
        }
        return String.join(" → ", names);
    }

    /**
     * 造一行成功结果
     *
     * @param row       导入行
     * @param nameByKey 品种主键到名称
     * @return 结果行
     */
    private HoldingImportResultVO.Row successRow(HoldingImportRow row, Map<String, String> nameByKey) {
        HoldingImportResultVO.Row item = new HoldingImportResultVO.Row();
        item.setSeq(row.getSeq());
        item.setVarietyName(nameByKey.get(row.getVarietyKey()));
        item.setSuccess(Boolean.TRUE);
        item.setShares(row.getShares());
        item.setUnitPrice(row.getUnitPrice());
        return item;
    }

    /**
     * 造一行失败结果，原因只在该行上说明
     *
     * @param row       导入行
     * @param nameByKey 品种主键到名称
     * @param message   失败原因
     * @return 结果行
     */
    private HoldingImportResultVO.Row failureRow(HoldingImportRow row, Map<String, String> nameByKey,
                                                 String message) {
        HoldingImportResultVO.Row item = new HoldingImportResultVO.Row();
        item.setSeq(row.getSeq());
        item.setVarietyName(nameByKey.get(row.getVarietyKey()));
        item.setSuccess(Boolean.FALSE);
        item.setMessage(message);
        return item;
    }

    /**
     * 把异常转成用户能看懂的原因，业务异常直接用其文案
     *
     * @param e 异常
     * @return 可读原因
     */
    private String reasonOf(RuntimeException e) {
        if (e instanceof BusinessException) {
            return e.getMessage();
        }
        String raw = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        if (raw.contains("Data too long")) {
            return "备注或字段超出数据库列宽，请把该笔的备注缩短后重试";
        }
        if (raw.contains("DataIntegrityViolation") || raw.contains("constraint")) {
            return "数据不符合表约束（多为必填项为空或重复）";
        }
        return "导入过程出错：" + raw;
    }

    /**
     * 把一行请求落到持仓，按动作分流
     *
     * @param row 单行请求
     */
    private void apply(HoldingImportRow row) {
        String action = row.getAction() == null ? "" : row.getAction().toUpperCase();
        switch (action) {
            case "BUY", "CONVERT_IN" -> applyBuy(row);
            case "SELL" -> applySell(row);
            case "CONVERT" -> applyConvertOut(row);
            default -> throw new BusinessException(HttpsCodeEnum.PARAMS_ERROR,
                    "不支持的动作：" + row.getAction());
        }
    }

    /**
     * 买入与转换转入：按金额折份额，或按手填份额入库
     *
     * @param row 单行请求
     */
    private void applyBuy(HoldingImportRow row) {
        HoldingBuyRequest request = new HoldingBuyRequest();
        request.setVarietyKey(row.getVarietyKey());
        request.setOpenDate(row.getTradeDate());
        request.setTradeNo(row.getTradeNo());
        request.setNote(row.getNote());
        if (row.getShares() != null && row.getShares().signum() > 0) {
            request.setShares(row.getShares());
            request.setCostPrice(row.getUnitPrice());
        } else {
            request.setAmount(row.getAmount());
        }
        holdingService.buy(request);
    }

    /**
     * 卖出：按份额或金额卖出，按金额时由服务端反解成交净值日
     *
     * @param row 单行请求
     */
    private void applySell(HoldingImportRow row) {
        HoldingSellRequest request = new HoldingSellRequest();
        request.setVarietyKey(row.getVarietyKey());
        request.setTradeDate(row.getTradeDate());
        request.setTradeNo(row.getTradeNo());
        request.setNote(row.getNote());
        // 账单反算的份额天然带舍入，允许小幅超出按可卖份额计
        request.setTolerateShortfall(Boolean.TRUE);
        if (row.getShares() != null && row.getShares().signum() > 0) {
            request.setShares(row.getShares());
            request.setUnitPrice(row.getUnitPrice());
        } else {
            request.setAmount(row.getAmount());
        }
        holdingService.sell(request);
    }

    /**
     * 转换转出：转出所得取「账单金额 + 找零 + 手续费」，按转出净值反算份额
     *
     * @param row 单行请求
     */
    private void applyConvertOut(HoldingImportRow row) {
        HoldingSellRequest request = new HoldingSellRequest();
        request.setVarietyKey(row.getVarietyKey());
        request.setTradeDate(row.getTradeDate());
        request.setTradeNo(row.getTradeNo());
        request.setNote(row.getNote() == null ? "转换转出" : row.getNote());
        request.setTolerateShortfall(Boolean.TRUE);
        if (row.getShares() != null && row.getShares().signum() > 0) {
            request.setShares(row.getShares());
            request.setUnitPrice(row.getUnitPrice());
        } else {
            BigDecimal outgoing = row.getTransferOutAmount() != null
                    && row.getTransferOutAmount().signum() > 0
                    ? row.getTransferOutAmount() : row.getAmount();
            request.setAmount(outgoing);
        }
        holdingService.sell(request);
    }

    /**
     * 按成交日升序、同日按「先建仓后扣减」排序，不依赖前端传参顺序
     *
     * @param rows 原始行
     * @return 排序后的行
     */
    private List<HoldingImportRow> sortForReplay(List<HoldingImportRow> rows) {
        List<HoldingImportRow> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator
                .comparing((HoldingImportRow row) -> row.getTradeDate() == null
                        ? LocalDate.MAX : row.getTradeDate())
                .thenComparing(row -> ACTION_ORDER.getOrDefault(
                        row.getAction() == null ? "" : row.getAction().toUpperCase(), 2))
                .thenComparing(row -> row.getSeq() == null ? Integer.MAX_VALUE : row.getSeq()));
        return sorted;
    }

    /**
     * 取各品种名称，失败行也要能显示出是哪只基金
     *
     * @param rows 导入行
     * @return 品种主键到名称
     */
    private Map<String, String> varietyNames(List<HoldingImportRow> rows) {
        Map<String, String> map = new HashMap<>();
        for (Variety variety : varietyMapper.selectListByQuery(QueryWrapper.create())) {
            if (variety.getVarietyKey() != null) {
                map.put(variety.getVarietyKey(), variety.getVarietyName());
            }
        }
        return map;
    }
}
