package com.lilac.engine;

import com.lilac.domain.vo.VarietyVO;
import com.lilac.enums.EstimateBranch;
import com.lilac.enums.FundCategory;
import com.lilac.enums.VarietyType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 统一分支判定测试，覆盖类型、联接基金、原始类型和代理缺失的组合
 */
class EstimateBranchResolverTest {

    private final EstimateBranchResolver resolver = new EstimateBranchResolver();

    /**
     * 未知类型与缺失品种不输出分支
     */
    @Test
    @DisplayName("未知类型走不可预估")
    void unknownCategoryIsUnavailable() {
        assertThat(resolver.resolve(null, "sh000300", "指数型-股票")).isEqualTo(EstimateBranch.UNAVAILABLE);
        assertThat(resolver.resolve(variety(FundCategory.UNKNOWN, "股票基金"), "sh000300", "股票型"))
                .isEqualTo(EstimateBranch.UNAVAILABLE);
    }

    /**
     * 黄金与债券优先走专属代理分支，不受指数类型影响
     */
    @Test
    @DisplayName("黄金债券优先专属分支")
    void goldAndBondUseDedicatedBranches() {
        assertThat(resolver.resolve(variety(FundCategory.GOLD, "黄金ETF联接C"), "sh518880", "指数型-其他"))
                .isEqualTo(EstimateBranch.GOLD_PROXY);
        assertThat(resolver.resolve(variety(FundCategory.BOND, "债券基金C"), "sh511010", "债券型"))
                .isEqualTo(EstimateBranch.BOND_PROXY);
    }

    /**
     * 场内 ETF 以及普通指数型的联接基金走指数直取
     */
    @Test
    @DisplayName("ETF与联接指数走指数直取")
    void etfAndLinkIndexUseIndexOnly() {
        VarietyVO etf = variety(FundCategory.ETF, "沪深300ETF");
        etf.setVarietyType(VarietyType.ETF);
        assertThat(resolver.resolve(etf, null, null)).isEqualTo(EstimateBranch.INDEX_ONLY);
        assertThat(resolver.resolve(variety(FundCategory.STOCK, "沪深300指数基金A"), "sh000300", "指数型-股票"))
                .isEqualTo(EstimateBranch.INDEX_ONLY);
        assertThat(resolver.resolve(variety(FundCategory.DIVIDEND, "中证红利ETF联接C"), "sh000922", "指数型-股票"))
                .isEqualTo(EstimateBranch.INDEX_ONLY);
    }

    /**
     * 红利非联接、普通股票、未知原始类型与缺少代理都走持仓加权
     */
    @Test
    @DisplayName("红利与普通股票默认持仓加权")
    void activeFundsFallBackToStockWeighted() {
        assertThat(resolver.resolve(variety(FundCategory.DIVIDEND, "中证红利指数A"), "sh000922", "指数型-股票"))
                .isEqualTo(EstimateBranch.STOCK_WEIGHTED);
        assertThat(resolver.resolve(variety(FundCategory.STOCK, "消费行业股票"), "sh000300", "股票型"))
                .isEqualTo(EstimateBranch.STOCK_WEIGHTED);
        assertThat(resolver.resolve(variety(FundCategory.STOCK, "指数基金A"), "sh000300", null))
                .isEqualTo(EstimateBranch.STOCK_WEIGHTED);
        assertThat(resolver.resolve(variety(FundCategory.STOCK, "指数基金A"), null, "指数型-股票"))
                .isEqualTo(EstimateBranch.STOCK_WEIGHTED);
    }

    /**
     * 构造默认场外品种
     *
     * @param category 基金类型
     * @param name     基金名称
     * @return 品种
     */
    private VarietyVO variety(FundCategory category, String name) {
        VarietyVO variety = new VarietyVO();
        variety.setVarietyKey("OF:000001");
        variety.setVarietyCode("000001");
        variety.setVarietyName(name);
        variety.setVarietyType(VarietyType.OF);
        variety.setCategory(category);
        return variety;
    }
}
