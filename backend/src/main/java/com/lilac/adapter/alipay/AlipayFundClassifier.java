package com.lilac.adapter.alipay;

import com.lilac.enums.AlipayAction;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 基金动作识别器，把账单行按商品名称里的关键词归类并剥出基金名称
 */
@Slf4j
@Component
public class AlipayFundClassifier {

    /**
     * 平台前缀，蚂蚁财富同一机构会写成多种，统一剥掉
     */
    private static final List<String> PREFIXES = List.of(
            "蚂蚁财富-", "蚂蚁（杭州）基金销售有限公司-", "蚂蚁基金-");

    /**
     * 动作词尾缀，长串必须排在短串前面，否则「-卖出至余额宝」会被「-卖出」截成「至余额宝」
     */
    private static final List<String> SUFFIXES = List.of(
            "-转入成功", "-转出成功", "-确认成功", "-转入中", "-转出中",
            "-买入退款", "-转换退款", "-卖出退款", "-确认成功退款",
            "-买入撤单", "-卖出撤单", "-撤单",
            "-现金分红至余额宝", "-现金分红至银行卡", "-现金分红",
            "-卖出至余额宝", "-卖出至银行卡", "-卖出至支付宝", "-卖出",
            "-买入至余额宝", "-买入",
            "-赎回至余额宝", "-赎回至银行卡", "-赎回");

    /**
     * 转换分隔符，只认「转换至」三个字，括号与破折号全由正则吃掉
     *
     * <p>支付宝至少出现过三种写法：`[转换至]`、`-「转换至」-`、`[转换至]`，括号分别是
     * 半角方括号与 U+300C/U+300D 书名号，写死任意一种都会漏行。</p>
     */
    private static final Pattern CONVERT_SPLIT = Pattern.compile(
            "[-－—]?[\\[［【「]?转换至[\\]］】」]?[-－—]?");

    /**
     * 转换的判定关键词，不看括号
     */
    private static final String CONVERT_WORD = "转换至";

    /**
     * 转换备注里的找零金额，如「0.84元转入余额宝」
     */
    private static final Pattern REFUND_NOTE = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)元转入余额宝");

    /**
     * 退款类标记，命中即视为冲销而非新动作
     */
    private static final List<String> REFUND_WORDS = List.of("退款", "撤单");

    /**
     * 余额宝收益发放不是基金申赎，直接排除
     */
    private static final List<String> IGNORE_WORDS = List.of("余额宝-", "收益发放", "转账收款");

    /**
     * 交易号前 8 位表示的下单日，长度不足时判为无效
     */
    private static final int ORDER_DATE_LENGTH = 8;

    private final TradingDayResolver tradingDayResolver;

    /**
     * 注入交易日判定，成交净值日按交易日历顺延
     *
     * @param tradingDayResolver 交易日判定
     */
    @Autowired
    public AlipayFundClassifier(TradingDayResolver tradingDayResolver) {
        this.tradingDayResolver = tradingDayResolver;
    }

    /**
     * 无交易日历的构造，只按周末与 15 点口径换算，供离线解析与单元测试使用
     */
    public AlipayFundClassifier() {
        this.tradingDayResolver = TradingDayResolver.weekendOnly();
    }

    /**
     * 把账单行逐条识别为基金动作；转换行会产出转出与转入两个动作
     *
     * @param rows 账单行
     * @return 识别结果，无法归类的也保留，action 为 UNKNOWN
     */
    public List<AlipayFundOrder> classify(List<AlipayBillRow> rows) {
        List<AlipayFundOrder> orders = new ArrayList<>();
        if (rows == null) {
            return orders;
        }
        for (AlipayBillRow row : rows) {
            if (row == null || row.getProductName() == null || row.getProductName().isBlank()) {
                continue;
            }
            String product = row.getProductName().strip();
            if (ignored(product)) {
                continue;
            }
            AlipayFundOrder order = new AlipayFundOrder();
            // 退款行的交易号是「原交易号_退款交易号」，归组只认前一段才能抵消原买入
            order.setTradeNo(headOfTradeNo(row.getTradeNo()));
            order.setProductName(product);
            order.setAmount(row.getAmount());
            order.setCreatedTime(row.getCreatedTime());
            order.setNote(row.getNote());
            order.setAction(actionOf(product));
            // 转换行的备注写着找零金额，转出所得 = 账单金额 + 退回余额宝的找零
            if (order.getAction() == AlipayAction.CONVERT) {
                order.setRefundAmount(refundNoteAmount(order.getNote()));
            }
            // 交易号日不受 15 点影响，转换与它的退款靠它配对
            order.setTradeDate(row.getOrderDate());
            LocalDate orderDate = orderDateOf(row);
            LocalTime orderTime = orderTimeOf(row, orderDate);
            order.setOrderDate(orderDate);
            order.setConfirmDate(confirmDateOf(order.getAction(), orderDate, orderTime));
            // 转换转入侧按 T+1 确认，与转出侧分开，不能共用同一个日期
            order.setTransferInDate(order.getAction() == AlipayAction.CONVERT
                    ? tradingDayResolver.nextTradingDay(order.getConfirmDate())
                    : order.getConfirmDate());
            fillFundNames(order, product);
            // 退款行记下它冲销的是同交易号上的原动作，上层据此抵消
            if (order.getAction() == AlipayAction.REFUND) {
                order.setRefundedTradeNo(row.getTradeNo());
            }
            orders.add(order);
            // 转换行的转入侧在账单里多数没有独立记录，这里补一条，否则转入基金永远没有买入批次
            if (order.getAction() == AlipayAction.CONVERT
                    && order.getTargetFundName() != null && !order.getTargetFundName().isBlank()) {
                orders.add(invertedSide(order));
            }
        }
        return orders;
    }

    /**
     * 由转换行派生转入侧的动作：金额取账单金额，日期取转入确认日，标记为转换转入
     *
     * @param order 转出侧动作
     * @return 转入侧动作
     */
    private AlipayFundOrder invertedSide(AlipayFundOrder order) {
        AlipayFundOrder target = new AlipayFundOrder();
        // 用「交易号#IN」区分，避免与转出侧在按交易号归组时被当成重复行删掉
        target.setTradeNo(order.getTradeNo() + AlipayAction.CONVERT_IN_SUFFIX);
        target.setProductName(order.getProductName());
        target.setAmount(order.getAmount());
        target.setCreatedTime(order.getCreatedTime());
        target.setTradeDate(order.getTradeDate());
        target.setOrderDate(order.getOrderDate());
        // 转入侧比转出侧晚一个交易日，这一条是与支付宝记录详情逐项核对过的
        target.setConfirmDate(order.getTransferInDate());
        target.setTransferInDate(order.getTransferInDate());
        target.setFundName(order.getTargetFundName());
        target.setAction(AlipayAction.CONVERT_IN);
        target.setNote("由「" + order.getFundName() + "」转换转入");
        return target;
    }

    /**
     * 从备注里取转换找零金额，没有或解析不出时返回 null
     *
     * @param note 原始行备注
     * @return 退回余额宝的金额
     */
    private BigDecimal refundNoteAmount(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        Matcher matcher = REFUND_NOTE.matcher(note);
        if (!matcher.find()) {
            return null;
        }
        try {
            return new BigDecimal(matcher.group(1));
        } catch (NumberFormatException e) {
            // 备注格式异常不影响主流程，按无找零处理
            log.warn("转换备注里的找零金额解析失败：{}", note);
            return null;
        }
    }

    /**
     * 取交易号的主体：退款行的「原交易号_退款交易号」只留原交易号，其余原样返回
     *
     * @param tradeNo 原始交易号
     * @return 归组用的交易号
     */
    private String headOfTradeNo(String tradeNo) {
        if (tradeNo == null) {
            return "";
        }
        String value = tradeNo.strip();
        int underscore = value.indexOf('_');
        return underscore > 0 ? value.substring(0, underscore) : value;
    }

    /**
     * 是否属于与基金申赎无关的行
     *
     * @param product 商品名称
     * @return 无关返回 true
     */
    private boolean ignored(String product) {
        return IGNORE_WORDS.stream().anyMatch(product::contains);
    }

    /**
     * 判断动作类型，先判退款再判转换，避免「转换退款」被当成转换
     *
     * @param product 商品名称
     * @return 动作
     */
    private AlipayAction actionOf(String product) {
        if (REFUND_WORDS.stream().anyMatch(product::contains)) {
            return AlipayAction.REFUND;
        }
        // 只认「转换至」三字，括号与破折号不参与判断，支付宝换写法也不会漏
        if (product.contains(CONVERT_WORD)) {
            return AlipayAction.CONVERT;
        }
        if (product.contains("现金分红")) {
            return AlipayAction.CASH_DIVIDEND;
        }
        if (product.contains("卖出") || product.contains("赎回")) {
            return AlipayAction.SELL;
        }
        if (product.contains("买入")) {
            return AlipayAction.BUY;
        }
        return AlipayAction.UNKNOWN;
    }

    /**
     * 剥掉平台前缀与动作尾缀，取出基金名称；转换与转换退款行还要分出转入的那只
     *
     * @param order   动作
     * @param product 商品名称
     */
    private void fillFundNames(AlipayFundOrder order, String product) {
        String cleaned = strip(product);
        // 转换退款行的名称里也带「转换至」，与转换行一样要拆成转出与转入两只
        if (!cleaned.contains(CONVERT_WORD)) {
            order.setFundName(cleaned);
            return;
        }
        String[] parts = CONVERT_SPLIT.split(cleaned, 2);
        order.setFundName(parts.length > 0 ? parts[0] : "");
        order.setTargetFundName(parts.length > 1 ? parts[1] : "");
        // 拆完两段末尾可能还挂着「-确认成功退款」之类的词，再剥一遍
        order.setFundName(strip(order.getFundName()));
        order.setTargetFundName(strip(order.getTargetFundName()));
    }

    /**
     * 迭代剥掉前缀与尾缀，直到不再变化，避免多层包裹只剥一层
     *
     * @param text 原始文本
     * @return 干净的基金名称
     */
    private String strip(String text) {
        String value = text == null ? "" : text.strip();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String prefix : PREFIXES) {
                if (value.startsWith(prefix)) {
                    value = value.substring(prefix.length()).strip();
                    changed = true;
                }
            }
            String trimmed = trimAction(value);
            if (!trimmed.equals(value)) {
                value = trimmed;
                changed = true;
            }
        }
        // 尾缀剥完后可能剩下孤立的分隔符，如「金信民兴债券C-」
        return trimSeparator(value);
    }

    /**
     * 去掉名称两端残留的连接符与空白
     *
     * @param text 文本
     * @return 清理后的文本
     */
    private String trimSeparator(String text) {
        String value = text == null ? "" : text;
        boolean changed = true;
        while (changed && !value.isEmpty()) {
            changed = false;
            for (String mark : List.of("-", "—", "－", "_", " ")) {
                if (value.endsWith(mark)) {
                    value = value.substring(0, value.length() - mark.length());
                    changed = true;
                }
                if (value.startsWith(mark)) {
                    value = value.substring(mark.length());
                    changed = true;
                }
            }
        }
        return value;
    }

    /**
     * 去掉名称末尾的动作词，只去一次，供 strip 循环调用
     *
     * @param text 文本
     * @return 去掉尾缀后的文本
     */
    private String trimAction(String text) {
        String value = text == null ? "" : text.strip();
        for (String suffix : SUFFIXES) {
            if (value.endsWith(suffix)) {
                return value.substring(0, value.length() - suffix.length()).strip();
            }
        }
        return value;
    }

    /**
     * 按动作取成交净值日：买入与转换的创建时刻可信，过 15 点顺延；
     * 卖出的创建时刻是到账时间，只取下单日，非交易日才顺延
     *
     * @param action    动作类型
     * @param orderDate 下单日
     * @param orderTime 下单时刻，不可信时为 null
     * @return 成交净值日
     */
    private LocalDate confirmDateOf(AlipayAction action, LocalDate orderDate, LocalTime orderTime) {
        if (action == AlipayAction.SELL) {
            // 卖出无法从账单判断 15 点前后，只看下单日；落在周末与节假日时只能顺延，否则取不到净值
            return tradingDayResolver.onOrAfter(orderDate);
        }
        return tradingDayResolver.confirmDateOf(orderDate, orderTime);
    }

    /**
     * 取真实下单日：交易号前 8 位可信时用它，否则退回创建时间的日期
     *
     * <p>「转入成功」这类行的交易创建时间是确认完成日（实测比修改时间还晚 72 小时），
     * 用它推净值日会错两三天，必须改用交易号日。</p>
     *
     * @param row 账单行
     * @return 下单日
     */
    private LocalDate orderDateOf(AlipayBillRow row) {
        if (row.getOrderDate() != null) {
            return row.getOrderDate();
        }
        return row.getCreatedTime() == null ? null : row.getCreatedTime().toLocalDate();
    }

    /**
     * 取下单时刻，创建时间不可信时返回 null 表示按当日处理
     *
     * <p>创建时间晚于修改时间在逻辑上不可能，说明该行创建时间填的是确认时刻，
     * 此时既不能用来定日期，也不能用来判 15 点。</p>
     *
     * @param row       账单行
     * @param orderDate 已确定的下单日
     * @return 下单时刻，不可信时为 null
     */
    private LocalTime orderTimeOf(AlipayBillRow row, LocalDate orderDate) {
        LocalDateTime created = row.getCreatedTime();
        if (created == null) {
            return null;
        }
        LocalDateTime modified = row.getModifiedTime();
        if (modified != null && created.isAfter(modified)) {
            log.info("交易创建时间晚于修改时间，按下单时刻不可信处理：{}", row.getTradeNo());
            return null;
        }
        // 创建时间与交易号日不是同一天，说明它不是下单时刻
        if (orderDate == null || !created.toLocalDate().equals(orderDate)) {
            return null;
        }
        return created.toLocalTime();
    }

    /**
     * 判断金额是否可作为一条独立订单，零或负值直接丢弃
     *
     * @param amount 金额
     * @return 可入账返回 true
     */
    public boolean usableAmount(BigDecimal amount) {
        return amount != null && amount.signum() > 0;
    }
}
