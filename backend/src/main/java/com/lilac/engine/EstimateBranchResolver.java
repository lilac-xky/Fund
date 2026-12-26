package com.lilac.engine;

import com.lilac.domain.vo.VarietyVO;
import com.lilac.enums.EstimateBranch;
import com.lilac.enums.FundCategory;
import com.lilac.enums.VarietyType;
import org.springframework.stereotype.Component;

/**
 * 预估分支唯一判定器，供取数准备、实时引擎与历史回测共用
 */
@Component
public class EstimateBranchResolver {

    /**
     * 按基金类型、品种类型、原始类型、名称与代理标的判定分支
     *
     * @param variety     品种
     * @param proxySymbol 已解析的代理标的
     * @param rawFundType 原始基金类型
     * @return 预估分支
     */
    public EstimateBranch resolve(VarietyVO variety, String proxySymbol, String rawFundType) {
        if (variety == null) {
            return EstimateBranch.UNAVAILABLE;
        }
        FundCategory category = variety.getCategory();
        if (category == null || category == FundCategory.UNKNOWN) {
            return EstimateBranch.UNAVAILABLE;
        }
        if (category == FundCategory.GOLD) {
            return EstimateBranch.GOLD_PROXY;
        }
        if (category == FundCategory.BOND) {
            return EstimateBranch.BOND_PROXY;
        }
        if (variety.getVarietyType() == VarietyType.ETF) {
            return EstimateBranch.INDEX_ONLY;
        }
        String rawType = rawFundType == null ? "" : rawFundType;
        String name = variety.getVarietyName();
        boolean linkFund = name != null && name.contains("联接");
        boolean dividendByIndex = category == FundCategory.DIVIDEND && linkFund;
        if (rawType.startsWith("指数型") && (category != FundCategory.DIVIDEND || dividendByIndex)
                && proxySymbol != null) {
            return EstimateBranch.INDEX_ONLY;
        }
        return EstimateBranch.STOCK_WEIGHTED;
    }
}
