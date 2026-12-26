package com.lilac.service.impl;

import cn.hutool.json.JSONUtil;
import com.lilac.config.FundClock;
import com.lilac.domain.dto.estimate.EstimateBatchRequest;
import com.lilac.domain.entity.EstimateFormalBatch;
import com.lilac.domain.vo.EstimateBatchVO;
import com.lilac.domain.vo.EstimateFormalBatchVO;
import com.lilac.domain.vo.EstimateVO;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.enums.SendStatus;
import com.lilac.mapper.EstimateFormalBatchMapper;
import com.lilac.service.EstimateFormalBatchService;
import com.lilac.service.EstimateService;
import com.lilac.service.EstimateSnapshotService;
import com.lilac.utils.ThrowUtils;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 正式预估批次实现，重算结果、留存与发送追踪共用同一批次
 */
@Slf4j
@Service
public class EstimateFormalBatchServiceImpl implements EstimateFormalBatchService {

    @Resource
    private EstimateService estimateService;

    @Resource
    private EstimateSnapshotService estimateSnapshotService;

    @Resource
    private EstimateFormalBatchMapper estimateFormalBatchMapper;

    @Resource
    private FundClock fundClock;

    @Value("${fund.estimate.formal-cutoff:15:00}")
    private String cutoffText;

    /**
     * 准备正式批次，已有批次直接复用，不存在时强制重算并在同一事务留存
     *
     * @param tradeDate 正式预估所属交易日
     * @return 正式批次与固定结果
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public EstimateFormalBatchVO prepare(LocalDate tradeDate) {
        ThrowUtils.throwIf(tradeDate == null, HttpsCodeEnum.PARAMS_ERROR, "正式预估交易日不能为空");
        EstimateFormalBatch existing = findByTradeDate(tradeDate);
        if (existing != null) {
            return toVO(existing, Boolean.TRUE);
        }
        EstimateBatchRequest request = new EstimateBatchRequest();
        request.setRefresh(Boolean.TRUE);
        EstimateBatchVO estimate = estimateService.estimateBatch(request);
        LocalDateTime computedAt = fundClock.now();
        EstimateFormalBatch batch = new EstimateFormalBatch();
        batch.setTradeDate(tradeDate);
        batch.setComputedAt(computedAt);
        batch.setDataDate(estimate.getDataDate());
        batch.setAfterClose(isAfterClose(tradeDate, computedAt));
        batch.setResultJson(JSONUtil.toJsonStr(estimate));
        batch.setSendStatus(SendStatus.PENDING);
        batch.setAttemptCount(0);
        estimateFormalBatchMapper.insertSelective(batch);
        estimateSnapshotService.saveBatch(allItems(estimate), tradeDate, batch.getId());
        log.info("正式预估批次已固定 批次={} 交易日={} 行情日期={} 收盘后补算={}",
                batch.getId(), tradeDate, estimate.getDataDate(), batch.getAfterClose());
        return toVO(batch, Boolean.FALSE);
    }

    /**
     * 记录邮件发送结果，成功时更新实际发送时间与正文路径
     *
     * @param batchId    批次主键
     * @param status     发送状态
     * @param contentPath 成功发送的正文路径
     * @return 是否记录成功
     */
    @Override
    public boolean recordOutcome(Long batchId, SendStatus status, String contentPath) {
        ThrowUtils.throwIf(batchId == null, HttpsCodeEnum.PARAMS_ERROR, "正式预估批次主键不能为空");
        ThrowUtils.throwIf(status == null, HttpsCodeEnum.PARAMS_ERROR, "正式预估发送状态不能为空");
        EstimateFormalBatch existing = estimateFormalBatchMapper.selectOneById(batchId);
        if (existing == null) {
            log.warn("正式预估批次不存在，发送结果未记录 batchId={}", batchId);
            return false;
        }
        EstimateFormalBatch update = new EstimateFormalBatch();
        update.setId(batchId);
        update.setSendStatus(status);
        update.setAttemptCount((existing.getAttemptCount() == null ? 0 : existing.getAttemptCount()) + 1);
        if (status == SendStatus.SENT || status == SendStatus.RESENT) {
            update.setSentAt(fundClock.now());
            update.setContentPath(contentPath);
        }
        return estimateFormalBatchMapper.update(update) > 0;
    }

    /**
     * 按交易日查询正式批次
     *
     * @param tradeDate 正式预估所属交易日
     * @return 正式批次，不存在返回 null
     */
    @Override
    public EstimateFormalBatchVO find(LocalDate tradeDate) {
        EstimateFormalBatch batch = findByTradeDate(tradeDate);
        return batch == null ? null : toVO(batch, Boolean.TRUE);
    }

    /**
     * 取交易日对应的批次行
     *
     * @param tradeDate 正式预估所属交易日
     * @return 批次行，不存在返回 null
     */
    private EstimateFormalBatch findByTradeDate(LocalDate tradeDate) {
        if (tradeDate == null) {
            return null;
        }
        return estimateFormalBatchMapper.selectOneByQuery(QueryWrapper.create()
                .eq(EstimateFormalBatch::getTradeDate, tradeDate));
    }

    /**
     * 判断本次计算是否属于收盘后补算
     *
     * @param tradeDate  预估所属交易日
     * @param computedAt 实际计算时间
     * @return 收盘后补算返回 true
     */
    private Boolean isAfterClose(LocalDate tradeDate, LocalDateTime computedAt) {
        if (computedAt.toLocalDate().isAfter(tradeDate)) {
            return Boolean.TRUE;
        }
        if (computedAt.toLocalDate().isBefore(tradeDate)) {
            return Boolean.FALSE;
        }
        LocalTime cutoff = LocalTime.of(15, 0);
        try {
            cutoff = LocalTime.parse(cutoffText == null ? "15:00" : cutoffText.trim());
        } catch (RuntimeException e) {
            log.warn("正式预估收盘时刻配置非法，按 15:00 处理：{}", cutoffText);
        }
        return !computedAt.toLocalTime().isBefore(cutoff);
    }

    /**
     * 合并可预估与不可预估条目，保证正式留存不丢任何一只
     *
     * @param estimate 预估总览
     * @return 全部条目
     */
    private List<EstimateVO> allItems(EstimateBatchVO estimate) {
        List<EstimateVO> items = new ArrayList<>();
        if (estimate.getItems() != null) {
            items.addAll(estimate.getItems());
        }
        if (estimate.getUnavailableItems() != null) {
            items.addAll(estimate.getUnavailableItems());
        }
        return items;
    }

    /**
     * 批次实体转视图并还原固定结果
     *
     * @param batch 批次实体
     * @param reused 是否复用已有批次
     * @return 批次视图
     */
    private EstimateFormalBatchVO toVO(EstimateFormalBatch batch, Boolean reused) {
        EstimateFormalBatchVO vo = new EstimateFormalBatchVO();
        vo.setId(batch.getId());
        vo.setTradeDate(batch.getTradeDate());
        vo.setComputedAt(batch.getComputedAt());
        vo.setDataDate(batch.getDataDate());
        vo.setAfterClose(batch.getAfterClose());
        vo.setEstimate(JSONUtil.toBean(batch.getResultJson(), EstimateBatchVO.class));
        vo.setReused(reused);
        vo.setSendStatus(batch.getSendStatus());
        vo.setAttemptCount(batch.getAttemptCount());
        vo.setSentAt(batch.getSentAt());
        vo.setContentPath(batch.getContentPath());
        return vo;
    }
}
