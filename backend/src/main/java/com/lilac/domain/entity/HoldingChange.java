package com.lilac.domain.entity;

import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.HoldingRecordType;
import com.lilac.enums.HoldingSourceType;
import com.mybatisflex.annotation.Table;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 持仓变动历史，买入与卖出逐笔留存
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Table(value = "holding_change", camelToUnderline = false, comment = "持仓变动历史，买入与卖出逐笔留存，不做覆盖与删除")
public class HoldingChange extends BaseEntity {

    /**
     * 所持品种的业务主键，与品种注册表 varietyKey 对应
     */
    private String varietyKey;

    /**
     * 变动类型，买入或卖出
     */
    private HoldingChangeType changeType;

    /**
     * 本次变动份额，以正数记录
     */
    private BigDecimal shares;

    /**
     * 成交单价，买入取成本价，卖出取被扣份额的加权成本
     */
    private BigDecimal unitPrice;

    /**
     * 变动后该品种合计份额
     */
    private BigDecimal afterShares;

    /**
     * 备注，买入带身份回显，卖出带扣减说明
     */
    private String note;

    /**
     * 业务日期，买入为建仓日期，卖出为卖出日期，补录时可指定过去
     */
    private LocalDate openDate;

    /**
     * 买入对应的持仓批次主键，供更正与撤销定位；卖出与历史行为空
     */
    private Long holdingId;

    /**
     * 卖出发生前的合计份额，供更正卖出时核对与回放
     */
    private BigDecimal beforeShares;

    /**
     * 来源渠道的交易号，账单导入时写入，用于跨次导入去重；手工录入为空
     */
    private String tradeNo;

    /**
     * 记录用途：真实交易、审计更正、撤销说明；旧记录为空
     */
    private HoldingRecordType recordType;

    /**
     * 来源渠道：手工、支付宝导入、系统生成；旧记录为空
     */
    private HoldingSourceType sourceType;

    /**
     * 审计说明指向的原始留痕主键
     */
    private Long relatedChangeId;

    /**
     * 回放的稳定排序键，等价账单替换沿用原买入实际使用的排序键；为空按默认规则推算
     */
    private Long replayOrder;
}
