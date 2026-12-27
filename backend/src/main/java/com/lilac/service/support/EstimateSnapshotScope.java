package com.lilac.service.support;

import com.lilac.domain.vo.EstimateFormalBatchVO;
import com.lilac.domain.vo.EstimateSnapshotVO;
import com.lilac.domain.vo.EstimateVO;
import com.lilac.enums.EstimateBranch;
import com.lilac.enums.FundCategory;

import java.time.LocalDate;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 校准和净值等待共用的固定名单与行情日期检查
 */
public final class EstimateSnapshotScope {

    /**
     * 工具类由静态方法提供账本留存检查
     */
    private EstimateSnapshotScope() {
    }

    /**
     * 取正式批次固定结果中可预估的品种
     */
    public static Set<String> estimableKeys(EstimateFormalBatchVO batch) {
        if (batch == null || batch.getEstimate() == null || batch.getEstimate().getItems() == null) {
            return Set.of();
        }
        return batch.getEstimate().getItems().stream().map(EstimateVO::getVarietyKey)
                .filter(key -> key != null && !key.isBlank()).collect(Collectors.toSet());
    }

    /**
     * 解释行情日期与校准日不能对应的原因
     */
    public static String alignmentIssue(EstimateSnapshotVO snapshot, LocalDate tradeDate) {
        LocalDate quoteDate = snapshot.getQuoteDate();
        boolean bondProxy = snapshot.getBranch() == EstimateBranch.BOND_PROXY
                && snapshot.getCategory() == FundCategory.BOND;
        String source = snapshot.getQuoteDateSource();
        if (bondProxy && "BOND_PROXY_MIXED_DATES".equals(source)) {
            return "多代理行情混有不同交易日或部分日期缺失，已跳过校准";
        }
        if (quoteDate == null) {
            return bondProxy ? "债券代理留存缺少行情日期与可判定来源，待复核，不参与校准" : null;
        }
        if (quoteDate.equals(tradeDate)) {
            return null;
        }
        if (bondProxy && quoteDate.isBefore(tradeDate) && "BOND_NAV_DATE_FALLBACK".equals(source)) {
            return null;
        }
        if (bondProxy && source == null) {
            return "债券旧留存缺少行情来源证据，无法判断日期代表行情日还是净值日，待复核，已跳过";
        }
        return "留存行情日期为 " + quoteDate + "，与校准日 " + tradeDate + " 不对应（行情日期不对应），已跳过";
    }
}
