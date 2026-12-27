package com.lilac.service;

import com.lilac.domain.vo.EstimateFormalBatchVO;
import com.lilac.enums.SendStatus;

import java.time.LocalDate;

/**
 * 正式预估批次业务接口，固定收盘前邮件与晚间校准共用的结果
 */
public interface EstimateFormalBatchService {

    /**
     * 准备指定交易日的正式预估，已有批次直接复用，否则重算并留存
     *
     * @param tradeDate 正式预估所属交易日
     * @return 正式批次与固定结果
     */
    EstimateFormalBatchVO prepare(LocalDate tradeDate);

    /**
     * 记录正式批次的邮件发送结果
     *
     * @param batchId    批次主键
     * @param status     发送状态
     * @param contentPath 成功发送的正文路径
     * @return 是否记录成功
     */
    boolean recordOutcome(Long batchId, SendStatus status, String contentPath);

    /**
     * 按交易日查询正式批次
     *
     * @param tradeDate 正式预估所属交易日
     * @return 正式批次，不存在返回 null
     */
    EstimateFormalBatchVO find(LocalDate tradeDate);
}
