package com.lilac.adapter.alipay;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 简称对全称的匹配回归：账单用简称时也必须能列出候选代码
 */
class FundNameShortFormTest {

    private final FundNameMatcher matcher = new FundNameMatcher();

    /**
     * 「博时黄金」对「博时黄金ETF联接C」是前缀关系，必须判为可候选
     *
     * <p>两者 Dice 相似度只有 0.57，单靠阈值会被漏掉，使用者就看不到任何代码。</p>
     */
    @Test
    @DisplayName("简称是全称前缀时进候选")
    void shortNameIsPrefix() {
        String bill = matcher.normalize("博时黄金");
        String full = matcher.normalize("博时黄金ETF联接C");
        String fullA = matcher.normalize("博时黄金ETF联接A");

        // 相似度确实很低，说明阈值拦不住这类
        assertThat(matcher.similarity(bill, full)).isLessThan(0.72);
        // 但前缀判定必须成立
        assertThat(matcher.prefixOf(bill, full)).isTrue();
        assertThat(matcher.prefixOf(bill, fullA)).isTrue();
    }

    /**
     * 去掉尾部后共用词干也要判为可候选
     */
    @Test
    @DisplayName("去掉尾部后共用词干时进候选")
    void sharedStemAfterStrippingTail() {
        // 「指数C」vs「ETF发起联接C」
        assertThat(matcher.sharedStem(
                matcher.normalize("天弘中证人工智能主题指数C"),
                matcher.normalize("天弘中证人工智能主题ETF发起联接C"))).isTrue();

        // 「ETF联接(QDII)C」vs「ETF发起联接(QDII)C人民币」
        assertThat(matcher.sharedStem(
                matcher.normalize("嘉实纳斯达克100ETF联接(QDII)C"),
                matcher.normalize("嘉实纳斯达克100ETF发起联接(QDII)C人民币"))).isTrue();
    }

    /**
     * 去尾后完全相同的简称，sharedStem 也成立
     *
     * <p>「国泰黄金」与「国泰黄金ETF联接C」去尾后都是「国泰黄金」，
     * 这本来就是同一只基金，判为可候选是正确的。</p>
     */
    @Test
    @DisplayName("去尾后相同的简称判为可候选")
    void shortNameEqualsStem() {
        assertThat(matcher.sharedStem(
                matcher.normalize("国泰黄金"),
                matcher.normalize("国泰黄金ETF联接C"))).isTrue();
        assertThat(matcher.prefixOf(
                matcher.normalize("国泰黄金"),
                matcher.normalize("国泰黄金ETF联接C"))).isTrue();
    }

    /**
     * 词干过短时不判，避免过泛的词把不相干的基金带进来
     */
    @Test
    @DisplayName("词干过短不判")
    void tooShortStemRejected() {
        // 只有两个字，不足以判定同一只基金
        assertThat(matcher.prefixOf(
                matcher.normalize("黄金"),
                matcher.normalize("国泰黄金ETF联接C"))).isFalse();
        assertThat(matcher.sharedStem(
                matcher.normalize("黄金"),
                matcher.normalize("国泰黄金ETF联接C"))).isFalse();
    }

    /**
     * 完全不同的基金不能因为都含某个词就被判进来
     */
    @Test
    @DisplayName("不同基金不误判")
    void unrelatedFundsRejected() {
        assertThat(matcher.prefixOf(
                matcher.normalize("博时黄金"),
                matcher.normalize("国泰黄金ETF联接C"))).isFalse();
        assertThat(matcher.sharedStem(
                matcher.normalize("博时黄金"),
                matcher.normalize("国泰黄金ETF联接C"))).isFalse();
    }
}
