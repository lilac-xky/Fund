package com.lilac.service.impl;

import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingImportRequest;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.vo.HoldingImportResultVO;
import com.lilac.domain.vo.HoldingSummaryVO;
import com.lilac.domain.vo.HoldingVO;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.exception.BusinessException;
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
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 账单批量导入实现，整批在同一事务内按成交日回放，任一行失败整批回滚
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

    /**
     * 整批导入，按成交日与动作类型重排后逐行回放
     *
     * <p>不开事务方法级注解：内部调用的 buy / sell 各自带事务，一旦某行抛异常，
     * 内层事务会被标记 rollback-only，外层捕获后仍会在提交时抛
     * UnexpectedRollbackException，把真实原因盖掉。这里改为整批走一个
     * TransactionTemplate 包裹，失败时显式回滚并把原因带出去。</p>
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
        // 用一个可写的持有者把失败原因带出事务回调，避免靠异常传递导致回滚信息被覆盖
        FailureHolder failure = new FailureHolder();
        HoldingImportResultVO vo = transactionTemplate.execute(status -> {
            HoldingImportResultVO result = doImport(request, status, failure);
            return result;
        });
        return vo == null ? failure.toResult() : vo;
    }

    /**
     * 事务外预热净值：导入按金额折算份额依赖它，而净值此前只在加持仓时才拉
     *
     * <p>必须放在事务外：拉取是慢操作且失败不该让整批回滚；放在事务内还会被
     * 回滚信息污染。判据是「这批里最早的成交日早于库里已有的最早净值」——
     * 完全没有数据的基金也算命中，只补它们，已经够用的不重复打上游。</p>
     *
     * @param rows 待导入行
     */
    private void preloadNetWorth(List<HoldingImportRow> rows) {
        Map<String, LocalDate> earliestByCode = new HashMap<>();
        for (HoldingImportRow row : rows) {
            if (row.getTradeDate() == null) {
                continue;
            }
            Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                    .eq(Variety::getVarietyKey, row.getVarietyKey()));
            if (variety == null || variety.getVarietyCode() == null) {
                continue;
            }
            String code = variety.getVarietyCode();
            LocalDate current = earliestByCode.get(code);
            if (current == null || row.getTradeDate().isBefore(current)) {
                earliestByCode.put(code, row.getTradeDate());
            }
        }
        for (Map.Entry<String, LocalDate> entry : earliestByCode.entrySet()) {
            String code = entry.getKey();
            LocalDate needFrom = entry.getValue();
            LocalDate haveFrom = fundNetWorthService.earliestDate(code);
            // 库里已有更早的净值就不必再拉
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
     * 在一个事务内逐行回放，失败时标记回滚并把原因写进持有者
     *
     * @param request 批量导入请求
     * @param status  事务状态，用于显式标记回滚
     * @param failure 失败信息持有者
     * @return 导入结果
     */
    private HoldingImportResultVO doImport(HoldingImportRequest request,
                                           TransactionStatus status, FailureHolder failure) {
        List<HoldingImportRow> rows = sortForReplay(request.getRows());
        Map<String, String> nameByKey = varietyNames(rows);

        List<HoldingImportResultVO.Row> results = new ArrayList<>();
        int imported = 0;
        for (HoldingImportRow row : rows) {
            HoldingImportResultVO.Row item = new HoldingImportResultVO.Row();
            item.setSeq(row.getSeq());
            item.setVarietyName(nameByKey.get(row.getVarietyKey()));
            try {
                apply(row);
                item.setSuccess(Boolean.TRUE);
                imported++;
            } catch (RuntimeException e) {
                // 显式标记回滚，并把可读原因带出事务回调
                status.setRollbackOnly();
                item.setSuccess(Boolean.FALSE);
                item.setMessage(reasonOf(e));
                results.add(item);
                failure.fill(results, item.getMessage());
                log.warn("账单批量导入在第 {} 行中断：{}", results.size(), e.getMessage(), e);
                return failure.toResult();
            }
            results.add(item);
        }

        HoldingImportResultVO vo = new HoldingImportResultVO();
        vo.setImportedCount(imported);
        vo.setSkippedCount(0);
        vo.setRows(results);
        vo.setNote("已导入 " + imported + " 条，整批在一个事务内完成");
        log.info("账单批量导入完成，共 {} 行", imported);
        return vo;
    }

    /**
     * 失败信息持有者，把事务回调里的失败结果传出来
     */
    private static final class FailureHolder {

        private List<HoldingImportResultVO.Row> rows;

        private String message;

        /**
         * 记录失败行与原因
         *
         * @param rows    已处理的行
         * @param message 失败原因
         */
        void fill(List<HoldingImportResultVO.Row> rows, String message) {
            this.rows = rows;
            this.message = message;
        }

        /**
         * 转成失败结果
         *
         * @return 导入结果
         */
        HoldingImportResultVO toResult() {
            HoldingImportResultVO vo = new HoldingImportResultVO();
            vo.setImportedCount(0);
            vo.setSkippedCount(0);
            vo.setRows(rows == null ? List.of() : rows);
            vo.setNote(message == null ? "整批未写入"
                    : "第 " + rows.size() + " 行失败，整批未写入：" + message);
            return vo;
        }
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
        // 数据库层异常往往只抛出很技术的描述，补一句人能照做的建议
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
     * 卖出：优先按金额反算份额，反算结果超出持有时按清仓处理
     *
     * <p>支付宝的卖出只有到账金额，真实份额在「记录详情」里。按金额 ÷ 当日净值反算时，
     * 净值日一旦差一天（15 点后下单会顺延），份额就会差出零点几份，表现为「卖出超过持有」。
     * 这类差额绝大多数是清仓卖出，所以差额在 1% 以内时直接按清仓处理。</p>
     *
     * @param row 单行请求
     */
    private void applySell(HoldingImportRow row) {
        HoldingSellRequest request = new HoldingSellRequest();
        request.setVarietyKey(row.getVarietyKey());
        request.setTradeDate(row.getTradeDate());
        request.setTradeNo(row.getTradeNo());
        request.setNote(row.getNote());
        if (row.getShares() != null && row.getShares().signum() > 0) {
            request.setShares(row.getShares());
            request.setUnitPrice(row.getUnitPrice());
            holdingService.sell(request);
            return;
        }
        try {
            request.setAmount(row.getAmount());
            holdingService.sell(request);
        } catch (BusinessException e) {
            // 份额反算超出持有：差额小说明是净值日差一天造成的，按清仓重试
            if (!isOversell(e.getMessage())) {
                throw e;
            }
            BigDecimal held = heldShares(row.getVarietyKey(), row.getTradeDate());
            BigDecimal needed = row.getAmount() == null || row.getUnitPrice() == null
                    ? null : roughShares(row.getAmount(), row.getVarietyKey(), row.getTradeDate());
            // 只有差额在 1% 以内才按清仓处理，真实超卖要报出来让人查
            if (held.signum() <= 0 || needed == null
                    || needed.subtract(held).compareTo(held.multiply(new BigDecimal("0.01"))) > 0) {
                throw e;
            }
            request.setAmount(null);
            request.setShares(null);
            request.setClearAll(Boolean.TRUE);
            request.setNote((row.getNote() == null ? "" : row.getNote() + "；")
                    + "按金额反算的份额超过持有，已按清仓处理");
            holdingService.sell(request);
        }
    }

    /**
     * 取某品种在指定日期之前已建仓的份额合计
     *
     * @param varietyKey 品种主键
     * @param tradeDate  成交日
     * @return 份额合计
     */
    private BigDecimal heldShares(String varietyKey, LocalDate tradeDate) {
        HoldingSummaryVO summary = holdingService.summaryOf(varietyKey);
        return summary == null || summary.getTotalShares() == null
                ? BigDecimal.ZERO : summary.getTotalShares();
    }

    /**
     * 估算按金额反算出的份额，用于判断超额幅度
     *
     * @param amount     金额
     * @param varietyKey 品种主键
     * @param tradeDate  成交日
     * @return 估算份额，取不到净值时返回 null
     */
    private BigDecimal roughShares(BigDecimal amount, String varietyKey, LocalDate tradeDate) {
        Variety variety = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, varietyKey));
        if (variety == null || variety.getVarietyCode() == null) {
            return null;
        }
        java.util.List<com.lilac.adapter.model.FundNetWorthPoint> points =
                fundNetWorthService.listRange(variety.getVarietyCode(),
                        tradeDate.minusDays(15), tradeDate);
        if (points.isEmpty()) {
            return null;
        }
        BigDecimal nav = points.get(points.size() - 1).getUnitNetWorth();
        if (nav == null || nav.signum() <= 0) {
            return null;
        }
        return amount.divide(nav, 2, java.math.RoundingMode.HALF_UP);
    }

    /**
     * 判断异常是否为「份额反算超出持有」
     *
     * @param message 异常文案
     * @return 是则返回 true
     */
    private boolean isOversell(String message) {
        if (message == null) {
            return false;
        }
        return message.contains("卖出份额超过当前持有")
                || message.contains("份已建仓，请核对卖出日期或份额");
    }

    /**
     * 转换转出：转出所得取「账单金额 + 找零 + 手续费」，按转出净值反算份额
     *
     * <p>账单里的转换金额是<strong>转入金额</strong>，不是转出所得。转出侧要加回退回余额宝的
     * 找零与赎回费，否则反推的份额会偏小。传了 transferOutAmount 就直接用它。</p>
     *
     * @param row 单行请求
     */
    private void applyConvertOut(HoldingImportRow row) {
        HoldingSellRequest request = new HoldingSellRequest();
        request.setVarietyKey(row.getVarietyKey());
        request.setTradeDate(row.getTradeDate());
        request.setTradeNo(row.getTradeNo());
        request.setNote(row.getNote() == null ? "转换转出" : row.getNote());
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
                        ? java.time.LocalDate.MAX : row.getTradeDate())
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
