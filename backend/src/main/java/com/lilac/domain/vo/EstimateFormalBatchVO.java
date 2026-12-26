package com.lilac.domain.vo;

import com.lilac.enums.SendStatus;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 正式预估批次视图，带出固定结果与发送追踪信息
 */
@Data
public class EstimateFormalBatchVO implements Serializable {

    /**
     * 批次主键
     */
    private Long id;

    /**
     * 正式预估所属交易日
     */
    private LocalDate tradeDate;

    /**
     * 实际计算时间
     */
    private LocalDateTime computedAt;

    /**
     * 实际采用的行情日期
     */
    private LocalDate dataDate;

    /**
     * 是否收盘后补算
     */
    private Boolean afterClose;

    /**
     * 固定下来的完整预估结果
     */
    private EstimateBatchVO estimate;

    /**
     * 是否复用了已有批次
     */
    private Boolean reused;

    /**
     * 邮件发送状态
     */
    private SendStatus sendStatus;

    /**
     * 发送尝试次数
     */
    private Integer attemptCount;

    /**
     * 最近一次发送成功时间
     */
    private LocalDateTime sentAt;

    /**
     * 最近一次成功发送的正文路径
     */
    private String contentPath;

    private static final long serialVersionUID = 1L;
}
