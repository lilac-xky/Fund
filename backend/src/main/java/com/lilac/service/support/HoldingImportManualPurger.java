package com.lilac.service.support;

import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.ledger.HoldingChangeClassifier;
import com.lilac.domain.ledger.HoldingLedgerReplayer;
import com.lilac.enums.HoldingChangeType;
import com.lilac.mapper.HoldingChangeMapper;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 导入前手工流水清理器，只清与账单重叠的真实交易并保留补录与审计说明
 */
@Slf4j
@Component
public class HoldingImportManualPurger {

    private static final int MONEY_SCALE = 2;

    @Resource
    private HoldingChangeMapper holdingChangeMapper;

    @Resource
    private HoldingLedgerReplayer ledgerReplayer;

    @Resource
    private HoldingChangeClassifier changeClassifier;

    /**
     * 删掉该组基金里与账单重叠的手工流水，转换与补录照常保留
     *
     * @param unit 同一只基金（或一对转换基金）的全部行
     */
    public void purge(List<HoldingImportRow> unit) {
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
                if (noTradeNo && changeClassifier.classify(change).isTrade()) {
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
                ledgerReplayer.rebuildOrFail(key);
            }
            log.info("以账单为准 key={} 清除重叠手工流水 {} 条，保留补录 {} 条", key,
                    overlapped.size(), manual.size() - overlapped.size());
        }
    }

    /**
     * 从手工流水里挑出与账单重叠的那些：按基金核对总额，只删账单覆盖到的部分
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
     * 算手工流水与最近一笔账单交易相隔的天数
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
     * @return 金额，算不出返回 0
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
}
