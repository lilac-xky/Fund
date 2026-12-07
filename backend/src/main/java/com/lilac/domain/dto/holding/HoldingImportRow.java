package com.lilac.domain.dto.holding;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 账单批量导入的单行请求，一条对应一次买入、卖出或转换的一侧
 */
@Data
public class HoldingImportRow implements Serializable {

    /**
     * 行内序号，与预览时的一致，回传给前端定位失败行
     */
    private Integer seq;

    /**
     * 品种业务主键，导入前必须已注册
     */
    private String varietyKey;

    /**
     * 动作：BUY / SELL / CONVERT / CONVERT_IN
     */
    private String action;

    /**
     * 金额，元；买入与转换转入按它折算份额，卖出与转换转出按它反算份额
     */
    private BigDecimal amount;

    /**
     * 份额，手填时优先用它；转换转出侧可用 transferOutAmount 代替
     */
    private BigDecimal shares;

    /**
     * 成交净值日，买入是建仓日、卖出是业务日
     */
    private LocalDate tradeDate;

    /**
     * 成交净值，缺省时按 tradeDate 当日或之前最近净值折算
     */
    private BigDecimal unitPrice;

    /**
     * 转换转出所得，等于账单金额加找零加手续费；只有 CONVERT 行需要
     */
    private BigDecimal transferOutAmount;

    /**
     * 赎回费，元；账单没有这一列，留空按 0 处理
     */
    private BigDecimal feeAmount;

    /**
     * 来源交易号，用于跨次导入去重
     */
    private String tradeNo;

    /**
     * 备注，写明该行的来历
     */
    private String note;

    private static final long serialVersionUID = 1L;
}
