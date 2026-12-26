package com.lilac.service.impl;

import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingImportRequest;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.vo.HoldingImportResultVO;
import com.lilac.engine.EstimateCacheInvalidator;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.exception.BusinessException;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundNetWorthService;
import com.lilac.service.FundSnapshotService;
import com.lilac.service.HoldingImportService;
import com.lilac.service.HoldingService;
import com.lilac.service.support.HoldingImportGrouper;
import com.lilac.service.support.HoldingImportManualPurger;
import com.lilac.utils.ThrowUtils;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 账单批量导入实现，按基金分组各走一个事务，某只基金的数据不合只跳过它自己
 */
@Slf4j
@Service
public class HoldingImportServiceImpl implements HoldingImportService {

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
    private EstimateCacheInvalidator estimateCacheInvalidator;

    @Resource
    private HoldingImportGrouper importGrouper;

    @Resource
    private HoldingImportManualPurger manualPurger;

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
        List<HoldingImportRow> rows = importGrouper.sortForReplay(request.getRows());
        Map<String, String> nameByKey = varietyNames(rows);
        // 行对象本身带 equals，按引用记账才能区分内容相同的两行
        Map<HoldingImportRow, String> failureByRow = new IdentityHashMap<>();
        Set<HoldingImportRow> written = Collections.newSetFromMap(new IdentityHashMap<HoldingImportRow, Boolean>());
        List<String> skippedFunds = new ArrayList<>();
        int imported = 0;
        for (List<HoldingImportRow> unit : importGrouper.groupByFund(rows)) {
            String label = importGrouper.labelOf(unit, nameByKey);
            String failure;
            try {
                failure = transactionTemplate.execute(status -> {
                    // 账单写入或清理重叠手工记录都会改变预估范围
                    estimateCacheInvalidator.invalidateAfterCommit();
                    // 以账单为准时先清掉该基金的手工记录，否则聚合笔与明细笔会重复计入
                    if (Boolean.TRUE.equals(request.getReplaceManual())) {
                        manualPurger.purge(unit);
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
