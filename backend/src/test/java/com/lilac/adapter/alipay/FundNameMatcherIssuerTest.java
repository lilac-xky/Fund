package com.lilac.adapter.alipay;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 名称匹配的硬约束回归：同后缀不同发行人、不同份额类别都必须拦住
 */
class FundNameMatcherIssuerTest {

    private final FundNameMatcher matcher = new FundNameMatcher();

    /**
     * 真实错配：账单「中银稳健增利债券A」曾被对到「浦银稳健增利债券(LOF)A」
     *
     * <p>两者只差一个「中」与「浦」字，Dice 相似度 0.76 仍高于 0.72 阈值，
     * 光靠相似度会错配，必须靠名称开头硬拦。</p>
     */
    @Test
    @DisplayName("同后缀不同发行人不得判为同一只")
    void differentIssuerIsRejected() {
        String target = matcher.normalize("中银稳健增利债券A");
        String wrong = matcher.normalize("浦银稳健增利债券(LOF)A");

        // 相似度确实高，说明单靠阈值拦不住
        assertThat(matcher.similarity(target, wrong)).isGreaterThan(0.72);
        assertThat(matcher.plausiblySame(target, wrong)).isFalse();
    }

    /**
     * 同一只基金在两家平台的叫法差异，必须仍然判为同一只
     */
    @Test
    @DisplayName("同一只基金的叫法差异仍可匹配")
    void sameFundWithNamingDiffStillMatches() {
        // 蚂蚁多「债券」、天天少「债券」
        assertThat(matcher.plausiblySame(
                matcher.normalize("中信保诚至泰中短债债券C"),
                matcher.normalize("中信保诚至泰中短债C"))).isTrue();

        // 蚂蚁多「发起」、天天没有
        assertThat(matcher.plausiblySame(
                matcher.normalize("南方中证银行ETF联接C"),
                matcher.normalize("南方中证银行ETF发起联接C"))).isTrue();

        // 蚂蚁写「波动」、天天写「波」
        assertThat(matcher.plausiblySame(
                matcher.normalize("华泰柏瑞中证红利低波动ETF联接C"),
                matcher.normalize("华泰柏瑞中证红利低波ETF联接C"))).isTrue();

        // 蚂蚁少「人民币」
        assertThat(matcher.plausiblySame(
                matcher.normalize("摩根标普500指数(QDII)A"),
                matcher.normalize("摩根标普500指数(QDII)人民币A"))).isTrue();
    }

    /**
     * A 类与 C 类是不同份额，净值不同，绝不能互相匹配
     */
    @Test
    @DisplayName("A 类与 C 类不得互相匹配")
    void differentShareClassIsRejected() {
        assertThat(matcher.plausiblySame(
                matcher.normalize("中信保诚至泰中短债债券C"),
                matcher.normalize("中信保诚至泰中短债债券A"))).isFalse();
    }

    /**
     * 同公司但产品名不同，硬约束也要拦住
     *
     * <p>「中银稳健增利债券A」与「中银增利债券A」是两只不同基金（前者多「稳健」），
     * 开头四字分别是「中银稳健」与「中银增利」，硬约束正确判为不同。</p>
     */
    @Test
    @DisplayName("同公司不同产品名也要拦住")
    void sameIssuerDifferentProductIsRejected() {
        String target = matcher.normalize("中银稳健增利债券A");
        String near = matcher.normalize("中银增利债券A");
        // 产品名不同就不该自动等同
        assertThat(matcher.plausiblySame(target, near)).isFalse();
        // 相似度也不满分，两条信号一致
        assertThat(matcher.similarity(target, near)).isLessThan(1.0);
    }

    /**
     * 名称短于硬判长度时按实际长度比，不做无谓拦截
     */
    @Test
    @DisplayName("短名称按实际长度比较")
    void shortNameComparesByActualLength() {
        // 「金信民兴债券C」与「金信民兴」开头都是「金信民兴」
        assertThat(matcher.plausiblySame(
                matcher.normalize("金信民兴债券C"),
                matcher.normalize("金信民兴"))).isTrue();
        // 完全不同的两只
        assertThat(matcher.plausiblySame(
                matcher.normalize("金信民兴债券C"),
                matcher.normalize("兴全恒裕债券C"))).isFalse();
    }
}
