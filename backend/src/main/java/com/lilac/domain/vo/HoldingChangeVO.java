package com.lilac.domain.vo;

import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingRecordType;
import com.lilac.enums.HoldingSourceType;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 持仓变动历史视图
 */
@Data
public class HoldingChangeVO implements Serializable {

    /**
     * 主键
     */
    private Long id;

    /**
     * 所持品种的业务主键
     */
    private String varietyKey;

    /**
     * 品种名称，关联品种注册表带出，便于逐笔核对
     */
    private String varietyName;

    /**
     * 变动类型
     */
    private HoldingChangeType changeType;

    /**
     * 变动份额，正数
     */
    private BigDecimal shares;

    /**
     * 成交单价
     */
    private BigDecimal unitPrice;

    /**
     * 变动后合计份额
     */
    private BigDecimal afterShares;

    /**
     * 备注
     */
    private String note;

    /**
     * 业务日期，买入为建仓日期，卖出为操作当日
     */
    private LocalDate openDate;

    /**
     * 买入对应的持仓批次主键，供更正与撤销定位；卖出与历史行为空
     */
    private Long holdingId;

    /**
     * 本次变动金额，份额乘单价，供明细核对
     */
    private BigDecimal amount;

    /**
     * 来源渠道的交易号，账单导入的流水可在历史里按交易号核对
     */
    private String tradeNo;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 记录用途：真实交易、审计更正、撤销说明或待复核
     */
    private HoldingRecordType recordType;

    /**
     * 来源渠道
     */
    private HoldingSourceType sourceType;

    /**
     * 审计说明指向的原始留痕主键
     */
    private Long relatedChangeId;

    /**
     * 旧记录用途无法确认，需要人工复核
     */
    private Boolean needsReview;

    /**
     * 当前是否仍为有效交易；已撤销原交易为 false
     */
    private Boolean effective;

    private static final long serialVersionUID = 1L;
}
