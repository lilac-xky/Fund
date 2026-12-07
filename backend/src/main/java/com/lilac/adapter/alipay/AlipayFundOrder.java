package com.lilac.adapter.alipay;

import com.lilac.enums.AlipayAction;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 从账单行识别出的一条基金动作，已剥掉平台前缀并判出类型
 */
@Data
public class AlipayFundOrder {

    /**
     * 原始交易号，去重用
     */
    private String tradeNo;

    /**
     * 原始商品名称，留档核对
     */
    private String productName;

    /**
     * 从商品名称里剥出的基金名称，如「华商均衡成长混合C」
     */
    private String fundName;

    /**
     * 转换的转入基金名称，仅转换行有值
     */
    private String targetFundName;

    /**
     * 动作类型
     */
    private AlipayAction action;

    /**
     * 金额，元
     */
    private BigDecimal amount;

    /**
     * 下单时间，即账单里的交易创建时间；创建时间不可信时为 null
     */
    private LocalDateTime orderTime;

    /**
     * 账单里的交易创建时间原值，留档用于判断它是否可信
     */
    private LocalDateTime createdTime;

    /**
     * 真实下单日，取交易号前 8 位，不受 15 点规则影响
     */
    private LocalDate orderDate;

    /**
     * 按 15:00 口径换算出的成交净值日，转出侧与卖出用它
     */
    private LocalDate confirmDate;

    /**
     * 转换转入侧的成交净值日，比转出侧晚一个交易日
     */
    private LocalDate transferInDate;

    /**
     * 交易号前 8 位表示的下单日，不做 15 点顺延；转换与它的退款靠这个字段配对
     */
    private LocalDate tradeDate;

    /**
     * 原始行备注
     */
    private String note;

    /**
     * 转换找零退回余额宝的金额，取自备注「N.NN元转入余额宝」
     */
    private BigDecimal refundAmount;

    /**
     * 转换转出手续费，元；账单没有这一列，只能人工补或从记录详情抄
     */
    private BigDecimal feeAmount;

    /**
     * 若该行被判定为退款，其冲销的原交易号
     */
    private String refundedTradeNo;
}
