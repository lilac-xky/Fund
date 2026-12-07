package com.lilac.adapter.alipay;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * 基金名称相似度匹配，处理蚂蚁财富与天天基金对同一只基金的不同叫法
 */
@Component
public class FundNameMatcher {

    /**
     * 份额类别字母，末尾是这些之一时单独比对，A 类不能匹配到 C 类
     */
    private static final String CLASS_LETTERS = "ABCDEIY";

    /**
     * 参与「是否同一只」硬判定的名称开头字数
     *
     * <p>基金公司名多在 2~6 字（中银、浦银、南方、华泰柏瑞、中信保诚），
     * 取 4 字既能区分不同公司，又容得下「中信保诚至泰」这类较长的共同前缀。</p>
     */
    private static final int ISSUER_HEAD_LENGTH = 4;

    /**
     * 简称匹配的最短长度，「博时黄金」4 字可判前缀，「黄金」2 字太泛不判
     */
    private static final int MIN_PREFIX_LENGTH = 3;

    /**
     * 比对共同词干时要剥掉的尾部词，按长度从长到短
     */
    private static final List<String> STEM_TAILS = List.of(
            "ETF发起联接", "ETF联接", "发起联接", "联接", "指数增强", "指数",
            "人民币", "美元现汇", "美元钞", "美元", "现汇",
            "QDII", "LOF", "FOF", "ETF");

    /**
     * 品类词标记，仅供 issuerPrefix 展示用，不参与同一性判定
     */
    private static final List<String> ISSUER_MARKERS = List.of(
            "债券", "股票", "混合", "指数", "ETF", "联接", "货币", "量化",
            "LOF", "QDII", "FOF", "纯债", "短债", "中短债", "长债");

    /**
     * 归一化时丢掉的字符：标点、括号、空白、连接符
     */
    private static final List<Character> DROPPED = List.of(
            ' ', '\t', '\r', '\n', '　',
            '（', '）', '(', ')', '【', '】', '[', ']', '{', '}', '《', '》',
            '、', '，', ',', '.', '。', '·', '-', '—', '－', '_', '/', '\\', '|',
            ':', '：', ';', '；', '!', '！', '?', '？', '"', '\'', '“', '”', '‘', '’',
            '#', '&', '@', '%', '+', '*', '=');

    /**
     * 归一化：全角转半角、丢标点空白、字母统一大写
     *
     * @param raw 原始名称
     * @return 归一化名称
     */
    public String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder(raw.length());
        for (char ch : raw.toCharArray()) {
            if (DROPPED.contains(ch)) {
                continue;
            }
            builder.append(toHalfWidth(ch));
        }
        return builder.toString().toUpperCase(Locale.ROOT);
    }

    /**
     * 全角字母数字转半角，其余原样
     *
     * @param ch 原始字符
     * @return 转换后的字符
     */
    private char toHalfWidth(char ch) {
        // 全角字母数字在 0xFF01 到 0xFF5E，与半角差 0xFEE0
        if (ch >= '\uFF01' && ch <= '\uFF5E') {
            return (char) (ch - 0xFEE0);
        }
        return ch;
    }

    /**
     * 取份额类别字母，末尾不是字母类别时返回空串
     *
     * @param normalized 归一化名称
     * @return 类别字母，如 C
     */
    public String shareClass(String normalized) {
        if (normalized == null || normalized.isEmpty()) {
            return "";
        }
        char last = normalized.charAt(normalized.length() - 1);
        return CLASS_LETTERS.indexOf(last) >= 0 ? String.valueOf(last) : "";
    }

    /**
     * 判断某名称是否值得作为候选：字符逐个出现即可，不要求连续子串
     *
     * <p>账单「南方红利低波50ETF联接C」与全集「南方标普红利低波50ETF联接C」中间插了「标普」，
     * 用 SQL 的 LIKE '%账单名%' 查不到，故先在本地按字符覆盖率筛一遍再算相似度。</p>
     *
     * @param target     归一化后的目标名称
     * @param candidate  归一化后的候选名称
     * @param coverage   要求的字符覆盖率，0 到 1
     * @return 值得细算返回 true
     */
    public boolean covers(String target, String candidate, double coverage) {
        if (target == null || candidate == null || target.isEmpty() || candidate.isEmpty()) {
            return false;
        }
        if (candidate.contains(target)) {
            return true;
        }
        int hit = 0;
        int cursor = 0;
        for (char ch : target.toCharArray()) {
            int found = candidate.indexOf(ch, cursor);
            if (found >= 0) {
                hit++;
                cursor = found + 1;
            }
        }
        return (double) hit / target.length() >= coverage;
    }

    /**
     * 判断两个名称的份额类别是否可对，都无类别视为可对
     *
     * @param left  归一化名称
     * @param right 归一化名称
     * @return 可比返回 true
     */
    public boolean classCompatible(String left, String right) {
        String leftClass = shareClass(left);
        String rightClass = shareClass(right);
        if (leftClass.isEmpty() || rightClass.isEmpty()) {
            return true;
        }
        return leftClass.equals(rightClass);
    }

    /**
     * 判断账单名是否是候选名的前缀，「博时黄金」对「博时黄金ETF联接C」这类简称属于此列
     *
     * <p>这类简称与全称的 Dice 相似度只有 0.57，远低于 0.72 阈值，光靠相似度会全部漏掉。
     * 但它是可靠信号：账单用简称、全集用全称是平台间的常见差异。</p>
     *
     * @param target    账单归一化名称
     * @param candidate 候选归一化名称
     * @return 是前缀且长度不短于 {@link #MIN_PREFIX_LENGTH} 返回 true
     */
    public boolean prefixOf(String target, String candidate) {
        if (!prefixOfRaw(target, candidate)) {
            return false;
        }
        return true;
    }

    /**
     * 去掉份额类别后缀后再比前缀，「天弘中证人工智能主题指数C」与
     * 「天弘中证人工智能主题ETF发起联接C」去掉尾部后共用同一前缀
     *
     * @param target    账单归一化名称
     * @param candidate 候选归一化名称
     * @return 共用前缀返回 true
     */
    public boolean sharedStem(String target, String candidate) {
        String left = stripTail(target);
        String right = stripTail(candidate);
        if (left.isEmpty() || right.isEmpty()) {
            return false;
        }
        String shorter = left.length() <= right.length() ? left : right;
        String longer = left.length() <= right.length() ? right : left;
        // 共同前缀至少要 {@link #MIN_PREFIX_LENGTH} 个字，避免「黄金」这种过泛的词乱配
        if (shorter.length() < MIN_PREFIX_LENGTH) {
            return false;
        }
        return longer.startsWith(shorter);
    }

    /**
     * 剥掉尾部的份额类别与常见后缀词，供比对共同词干
     *
     * @param normalized 归一化名称
     * @return 去掉尾部后的文本
     */
    private String stripTail(String normalized) {
        if (normalized == null || normalized.isEmpty()) {
            return "";
        }
        String value = normalized;
        boolean changed = true;
        while (changed) {
            changed = false;
            // 先剥末尾的份额类别字母（A/C/E/I/Y）
            if (value.length() > MIN_PREFIX_LENGTH
                    && CLASS_LETTERS.indexOf(value.charAt(value.length() - 1)) >= 0) {
                value = value.substring(0, value.length() - 1);
                changed = true;
            }
            for (String tail : STEM_TAILS) {
                // 必须留够 MIN_PREFIX_LENGTH 个字，否则「国泰黄金」会被削成「国泰黄」
                if (value.endsWith(tail) && value.length() - tail.length() >= MIN_PREFIX_LENGTH) {
                    value = value.substring(0, value.length() - tail.length());
                    changed = true;
                }
            }
        }
        return value;
    }

    /**
     * 原始前缀判定，不做任何尾部处理
     *
     * @param target    账单归一化名称
     * @param candidate 候选归一化名称
     * @return 是前缀返回 true
     */
    private boolean prefixOfRaw(String target, String candidate) {
        if (target == null || candidate == null) {
            return false;
        }
        if (target.length() < MIN_PREFIX_LENGTH || target.length() >= candidate.length()) {
            return false;
        }
        return candidate.startsWith(target);
    }

    /**
     * 相似度：以最长公共子序列算 Dice 系数，取值 0 到 1
     *
     * @param left  归一化名称
     * @param right 归一化名称
     * @return 相似度
     */
    public double similarity(String left, String right) {
        if (left == null || right == null || left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        if (left.equals(right)) {
            return 1;
        }
        int lcs = longestCommonSubsequence(left, right);
        return (2.0 * lcs) / (left.length() + right.length());
    }

    /**
     * 取基金公司前缀，即名称里第一个品类词之前的部分，仅供展示与排查
     *
     * @param normalized 归一化名称
     * @return 公司前缀，识别不出时返回空串
     */
    public String issuerPrefix(String normalized) {
        if (normalized == null || normalized.isEmpty()) {
            return "";
        }
        int cut = normalized.length();
        for (String marker : ISSUER_MARKERS) {
            int index = normalized.indexOf(marker);
            if (index > 0 && index < cut) {
                cut = index;
            }
        }
        return normalized.substring(0, cut);
    }

    /**
     * 判断两个名称是否可能是同一只基金：份额类别一致，且开头若干字相同
     *
     * <p>拿「开头几个字」而不是「品类词前缀」比，是因为「中银稳健增利债券A」这类名字里
     * 公司名与产品名没有明确分隔词；改用开头的固定长度能稳定区分「中银…」与「浦银…」，
     * 又不影响「中信保诚至泰中短债债券C」与「中信保诚至泰中短债C」这类同公司差异。</p>
     *
     * @param target    账单里的名称（归一化）
     * @param candidate 全集或已注册品种的名称（归一化）
     * @return 可能同一只返回 true
     */
    public boolean plausiblySame(String target, String candidate) {
        if (!classCompatible(target, candidate)) {
            return false;
        }
        if (target == null || candidate == null || target.isEmpty() || candidate.isEmpty()) {
            return false;
        }
        int length = Math.min(ISSUER_HEAD_LENGTH, Math.min(target.length(), candidate.length()));
        if (length <= 0) {
            return true;
        }
        String leftHead = target.substring(0, length);
        String rightHead = candidate.substring(0, length);
        return leftHead.equals(rightHead);
    }

    /**
     * 最长公共子序列长度，名字都很短故直接二维动态规划
     *
     * @param left  左串
     * @param right 右串
     * @return 长度
     */
    private int longestCommonSubsequence(String left, String right) {
        int rows = left.length();
        int columns = right.length();
        int[] previous = new int[columns + 1];
        int[] current = new int[columns + 1];
        for (int row = 1; row <= rows; row++) {
            char leftChar = left.charAt(row - 1);
            for (int column = 1; column <= columns; column++) {
                if (leftChar == right.charAt(column - 1)) {
                    current[column] = previous[column - 1] + 1;
                } else {
                    current[column] = Math.max(previous[column], current[column - 1]);
                }
            }
            int[] swap = previous;
            previous = current;
            current = swap;
            java.util.Arrays.fill(current, 0);
        }
        return previous[columns];
    }
}
