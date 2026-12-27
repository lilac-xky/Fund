package com.lilac.task;

import com.lilac.config.FundClock;
import com.lilac.domain.entity.EstimateFormalBatch;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.mapper.EstimateFormalBatchMapper;
import com.lilac.utils.ThrowUtils;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 收盘前正式任务的日期和时段闸门，供正式批次与任务编排共用
 */
@Component
public class FormalTaskPolicy {

    @Resource
    private FundClock fundClock;

    @Resource
    private TradingCalendar tradingCalendar;

    @Resource
    private EstimateFormalBatchMapper estimateFormalBatchMapper;

    /**
     * 校验当前是否允许准备正式批次，已有批次只允许复用
     *
     * @param tradeDate 交易日
     */
    public void assertCanPrepare(LocalDate tradeDate) {
        LocalDateTime now = assertDateAllowed(tradeDate);
        if (hasBatch(tradeDate)) {
            return;
        }
        ThrowUtils.throwIf(tradeDate.isBefore(now.toLocalDate()), HttpsCodeEnum.PARAMS_ERROR,
                "过去日期没有正式批次，不能重新计算；仅可重发已有正式结果");
        TradingCalendar.PointSchedule schedule = tradingCalendar.scheduleOf(com.lilac.enums.SendPoint.PRE_CLOSE);
        ThrowUtils.throwIf(schedule == null, HttpsCodeEnum.PARAMS_ERROR,
                "收盘前提醒未配置或已关闭，不能创建正式批次");
        if (now.toLocalTime().isBefore(schedule.getTime())) {
            throw new com.lilac.exception.BusinessException(HttpsCodeEnum.PARAMS_ERROR,
                    "收盘前正式时间尚未到，请先使用邮件预览；当前不会创建批次或发送台账");
        }
        ThrowUtils.throwIf(!tradingCalendar.withinCatchUpWindow(schedule, tradeDate, now),
                HttpsCodeEnum.PARAMS_ERROR, "已超过收盘前补跑窗口，不能补造正式批次，仅可查看缺口");
    }

    /**
     * 校验明确重发是否有可复用的正式批次
     *
     * @param tradeDate 交易日
     */
    public void assertCanRedeliver(LocalDate tradeDate) {
        assertDateAllowed(tradeDate);
        ThrowUtils.throwIf(!hasBatch(tradeDate), HttpsCodeEnum.PARAMS_ERROR,
                "该交易日没有可重发的正式预估结果");
    }

    /**
     * 判断某交易日是否已有正式批次
     *
     * @param tradeDate 交易日
     * @return 已有批次返回 true
     */
    public boolean hasBatch(LocalDate tradeDate) {
        if (tradeDate == null) {
            return false;
        }
        EstimateFormalBatch batch = estimateFormalBatchMapper.selectOneByQuery(QueryWrapper.create()
                .eq(EstimateFormalBatch::getTradeDate, tradeDate));
        return batch != null;
    }

    /**
     * 拒绝空日期与未来日期并返回当前业务时间
     *
     * @param tradeDate 交易日
     * @return 当前业务时间
     */
    private LocalDateTime assertDateAllowed(LocalDate tradeDate) {
        LocalDateTime now = fundClock.now();
        ThrowUtils.throwIf(tradeDate == null, HttpsCodeEnum.PARAMS_ERROR, "正式预估交易日不能为空");
        ThrowUtils.throwIf(tradeDate.isAfter(now.toLocalDate()), HttpsCodeEnum.PARAMS_ERROR,
                "未来日期不能执行或重发正式预估");
        ThrowUtils.throwIf(!tradingCalendar.isTradingDay(tradeDate), HttpsCodeEnum.PARAMS_ERROR,
                tradeDate + " 非交易日，不能执行正式预估");
        return now;
    }
}
