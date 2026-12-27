package com.lilac.domain.entity;

import com.lilac.enums.SendStatus;
import com.mybatisflex.annotation.Table;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 收盘前正式预估批次，固定邮件与晚间校准共用的同一批结果
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Table(value = "estimate_formal_batch", camelToUnderline = false, comment = "收盘前正式预估批次")
public class EstimateFormalBatch extends BaseEntity {

    /**
     * 正式预估所属交易日
     */
    private LocalDate tradeDate;

    /**
     * 实际计算时间
     */
    private LocalDateTime computedAt;

    /**
     * 本次预估采用的行情日期
     */
    private LocalDate dataDate;

    /**
     * 是否收盘后补算
     */
    private Boolean afterClose;

    /**
     * 完整预估结果的 JSON
     */
    private String resultJson;

    /**
     * 邮件发送状态
     */
    private SendStatus sendStatus;

    /**
     * 邮件发送尝试次数
     */
    private Integer attemptCount;

    /**
     * 最近一次发送成功时间
     */
    private LocalDateTime sentAt;

    /**
     * 最近一次成功发送的邮件正文路径
     */
    private String contentPath;
}
