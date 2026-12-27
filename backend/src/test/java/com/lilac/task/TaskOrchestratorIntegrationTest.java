package com.lilac.task;

import com.lilac.config.TaskProperties;
import com.lilac.config.FundClock;
import com.lilac.domain.dto.send.SendRecordQueryRequest;
import com.lilac.domain.entity.EstimateFormalBatch;
import com.lilac.domain.vo.SendRecordVO;
import com.lilac.domain.vo.TaskOverviewVO;
import com.lilac.domain.vo.TaskPointStatusVO;
import com.lilac.engine.model.NetWorthReadiness;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.enums.SendPoint;
import com.lilac.enums.SendStatus;
import com.lilac.exception.BusinessException;
import com.lilac.mapper.SendRecordMapper;
import com.lilac.mapper.EstimateFormalBatchMapper;
import com.lilac.service.EstimateFormalBatchService;
import com.lilac.service.SendRecordService;
import com.lilac.task.model.PointOutcome;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 时点调度验收测试，留痕走真实数据库，邮件与产出用桩隔离
 */
@SpringBootTest
@Transactional
class TaskOrchestratorIntegrationTest {

    private static final LocalDate FRIDAY = LocalDate.of(2026, 10, 30);

    @Autowired
    private TaskOrchestrator orchestrator;

    @Autowired
    private TaskProperties taskProperties;

    /**
     * 收盘前时点的应发时刻，从配置读取，避免改了调度时间就得同步改测试
     *
     * @return 2026-10-30 当天的应发时刻
     */
    private LocalDateTime preCloseDue() {
        String time = taskProperties.getPoints().get("PRE_CLOSE").getTime();
        return FRIDAY.atTime(java.time.LocalTime.parse(time));
    }

    @Autowired
    private SendRecordService sendRecordService;

    @Autowired
    private SendRecordMapper sendRecordMapper;

    @Autowired
    private EstimateFormalBatchMapper estimateFormalBatchMapper;

    @MockitoBean
    private TaskOutcomeDispatcher taskOutcomeDispatcher;

    @MockitoBean
    private EstimateFormalBatchService estimateFormalBatchService;

    @MockitoBean
    private ClockGuard clockGuard;

    @MockitoBean
    private FundClock fundClock;

    @MockitoBean
    private com.lilac.service.NetWorthReadinessService netWorthReadinessService;

    /**
     * 清空留痕、恢复开关，并让产出默认成功、时钟默认正常，用例自己决定何时触发
     */
    @BeforeEach
    void setUp() {
        sendRecordMapper.deleteByQuery(QueryWrapper.create().where("1 = 1"));
        Mockito.when(fundClock.today()).thenReturn(FRIDAY);
        Mockito.when(fundClock.now()).thenReturn(preCloseDue());
        taskProperties.setEnabled(true);
        taskProperties.setSchedulerEnabled(true);
        Mockito.when(taskOutcomeDispatcher.dispatch(ArgumentMatchers.any(SendPoint.class),
                        ArgumentMatchers.any(LocalDate.class), ArgumentMatchers.anyBoolean()))
                .thenReturn(PointOutcome.ok("产出成功"));
        Mockito.when(clockGuard.inGuardWindow(ArgumentMatchers.any())).thenReturn(false);
        Mockito.when(clockGuard.sample(ArgumentMatchers.any())).thenReturn(java.util.Optional.empty());
        // 默认按「净值已到齐」处理，除专门验证等待的用例外都不该被晚间闸门挡住；
        // 编排层现在只走带 refresh 的三参重载，两个重载都桩上更稳
        Mockito.when(netWorthReadinessService.check(ArgumentMatchers.any(), ArgumentMatchers.any()))
                .thenReturn(ready());
        Mockito.when(netWorthReadinessService.check(ArgumentMatchers.any(), ArgumentMatchers.any(),
                        ArgumentMatchers.anyBoolean()))
                .thenReturn(ready());
    }

    /**
     * 造一份「已到齐」的就绪判定
     *
     * @return 就绪判定
     */
    private NetWorthReadiness ready() {
        NetWorthReadiness readiness = new NetWorthReadiness();
        readiness.setReady(true);
        readiness.setShouldWait(false);
        readiness.setNote("净值已全部到齐");
        return readiness;
    }

    /**
     * 造一份「还要等」的就绪判定
     *
     * @param pending 未出净值的只数
     * @return 就绪判定
     */
    private NetWorthReadiness waiting(int pending) {
        NetWorthReadiness readiness = new NetWorthReadiness();
        readiness.setReady(false);
        readiness.setShouldWait(true);
        readiness.setExpectedCount(pending);
        readiness.setArrivedCount(0);
        for (int i = 0; i < pending; i++) {
            NetWorthReadiness.Pending item = new NetWorthReadiness.Pending();
            item.setCode("00000" + i);
            item.setName("测试基金" + i);
            readiness.getPending().add(item);
        }
        readiness.setNote("还差 " + pending + " 只未出净值，等待中");
        return readiness;
    }

    /**
     * 晚间净值未到齐时不发信，留痕停在待发而不是成功或失败
     */
    @Test
    @DisplayName("晚间净值未到齐时不发信")
    void eveningWaitsForNetWorth() {
        Mockito.when(netWorthReadinessService.check(ArgumentMatchers.any(), ArgumentMatchers.any(),
                        ArgumentMatchers.anyBoolean()))
                .thenReturn(waiting(2));

        orchestrator.fireAt(SendPoint.EVENING, LocalDateTime.of(2026, 10, 30, 20, 0));

        SendRecordQueryRequest query = new SendRecordQueryRequest();
        query.setSendDate(FRIDAY);
        List<SendRecordVO> rows = sendRecordService.listSendRecord(query);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStatus()).isEqualTo(SendStatus.PENDING);
        // 一封都不该发出去，这是本条要钉住的核心行为
        Mockito.verify(taskOutcomeDispatcher, Mockito.never())
                .dispatch(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyBoolean());
    }

    /**
     * 净值到齐后晚间重试立刻补发，记为已补发
     */
    @Test
    @DisplayName("净值到齐后晚间重试补发成功")
    void eveningRetrySendsWhenReady() {
        // 固定挑一个交易日，避免用例在周末跑时被「非交易日」直接跳过
        orchestrator.retryEveningAt(LocalDateTime.of(FRIDAY, LocalTime.of(20, 30)));

        SendRecordQueryRequest query = new SendRecordQueryRequest();
        query.setSendDate(FRIDAY);
        List<SendRecordVO> rows = sendRecordService.listSendRecord(query)
                .stream().filter(row -> row.getSendPoint() == SendPoint.EVENING).toList();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStatus()).isEqualTo(SendStatus.RESENT);
    }

    /**
     * 晚间重试必须带上 refresh=true 去上游拉净值，只读库的判定在真实环境里永远等不到
     */
    @Test
    @DisplayName("晚间重试会主动刷新净值")
    void eveningRetryRefreshesNetWorth() {
        orchestrator.retryEveningAt(LocalDateTime.of(FRIDAY, LocalTime.of(20, 30)));

        Mockito.verify(netWorthReadinessService)
                .check(ArgumentMatchers.eq(FRIDAY), ArgumentMatchers.any(LocalDateTime.class),
                        ArgumentMatchers.eq(true));
    }

    /**
     * 定时到点触发（20:00 那一发）不刷新，交给自己之后的独立重试任务去拉，
     * 避免同一时刻既刷上游又跑校准
     */
    @Test
    @DisplayName("到点触发不额外刷新净值")
    void scheduledFireDoesNotRefresh() {
        orchestrator.fireAt(SendPoint.EVENING, LocalDateTime.of(2026, 10, 30, 20, 0));

        Mockito.verify(netWorthReadinessService)
                .check(ArgumentMatchers.any(LocalDate.class), ArgumentMatchers.any(LocalDateTime.class),
                        ArgumentMatchers.eq(false));
    }

    /**
     * 晚间仍在等净值时总览显示「等待净值」，不能标成过期未成功
     */
    @Test
    @DisplayName("等待净值时不标为过期")
    void waitingShowsWaitingLabel() {
        Mockito.when(fundClock.now()).thenReturn(FRIDAY.atTime(20, 0));
        Mockito.when(netWorthReadinessService.check(ArgumentMatchers.any(), ArgumentMatchers.any(),
                        ArgumentMatchers.anyBoolean()))
                .thenReturn(waiting(2));

        TaskOverviewVO overview = orchestrator.overview(FRIDAY);
        TaskPointStatusVO evening = overview.getItems().stream()
                .filter(item -> item.getPoint() == SendPoint.EVENING)
                .findFirst().orElseThrow();

        assertThat(evening.getStatusLabel()).isEqualTo("等待净值");
        assertThat(evening.getOverdue()).isFalse();
        assertThat(evening.getFailReason()).contains("还差 2 只");
    }

    /**
     * 应发时刻前手动触发必须在写台账和发信前拒绝
     */
    @Test
    @DisplayName("提前手动触发正式任务零写入")
    void earlyManualTriggerRejectedWithoutLedger() {
        Mockito.when(fundClock.now()).thenReturn(FRIDAY.atTime(10, 0));

        assertThatThrownBy(() -> orchestrator.triggerManually(SendPoint.PRE_CLOSE, FRIDAY, false))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("尚未到");

        assertThat(sendRecordService.listSendRecord(queryOf(FRIDAY))).isEmpty();
        Mockito.verify(taskOutcomeDispatcher, Mockito.never())
                .dispatch(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyBoolean());
    }

    /**
     * 未来日期不能触发生成或重发，且不写发送台账
     */
    @Test
    @DisplayName("未来日期拒绝手动触发与重发")
    void futureDateRejectedWithoutLedger() {
        LocalDate future = FRIDAY.plusDays(1);

        assertThatThrownBy(() -> orchestrator.triggerManually(SendPoint.PRE_CLOSE, future, false))
                .isInstanceOf(BusinessException.class).hasMessageContaining("未来");
        assertThatThrownBy(() -> orchestrator.redeliver(SendPoint.PRE_CLOSE, future))
                .isInstanceOf(BusinessException.class).hasMessageContaining("未来");
        assertThat(sendRecordService.listSendRecord(queryOf(future))).isEmpty();
    }

    /**
     * 过去日期没有正式批次时拒绝触发，不借用今日行情
     */
    @Test
    @DisplayName("历史无正式批次不能触发")
    void pastDateWithoutBatchRejected() {
        LocalDate later = FRIDAY.plusDays(3);
        Mockito.when(fundClock.today()).thenReturn(later);
        Mockito.when(fundClock.now()).thenReturn(later.atTime(10, 0));

        assertThatThrownBy(() -> orchestrator.triggerManually(SendPoint.PRE_CLOSE, FRIDAY, false))
                .isInstanceOf(BusinessException.class).hasMessageContaining("过去日期");
        assertThat(sendRecordService.listSendRecord(queryOf(FRIDAY))).isEmpty();
    }

    /**
     * 仅投递缺口通知不能被当成正式成功，后续仍可重试同一时点
     */
    @Test
    @DisplayName("缺口通知可重试且不永久占用正式任务")
    void gapNoticeIsRetryable() {
        PointOutcome gap = PointOutcome.ok("正式预估未产出，已投递缺口说明");
        gap.setGapNotice(Boolean.TRUE);
        gap.setContentPath("mail/gap.txt");
        Mockito.when(taskOutcomeDispatcher.dispatch(SendPoint.PRE_CLOSE, FRIDAY, false)).thenReturn(gap);

        PointOutcome first = orchestrator.triggerManually(SendPoint.PRE_CLOSE, FRIDAY, false);

        assertThat(first.isSuccess()).isTrue();
        List<SendRecordVO> failedRows = sendRecordService.listSendRecord(queryOf(FRIDAY));
        assertThat(failedRows).hasSize(1);
        assertThat(failedRows.get(0).getStatus()).isEqualTo(SendStatus.FAILED);
        assertThat(failedRows.get(0).getFailReason()).contains("缺口通知");

        PointOutcome retry = PointOutcome.ok("正式重试成功");
        retry.setFormalBatchId("7788");
        retry.setContentPath("mail/retry.txt");
        Mockito.when(taskOutcomeDispatcher.dispatch(SendPoint.PRE_CLOSE, FRIDAY, true)).thenReturn(retry);
        Mockito.when(estimateFormalBatchService.recordOutcome(7788L, SendStatus.RESENT, "mail/retry.txt"))
                .thenReturn(true);

        PointOutcome second = orchestrator.triggerManually(SendPoint.PRE_CLOSE, FRIDAY, false);

        assertThat(second.isSuccess()).isTrue();
        assertThat(sendRecordService.listSendRecord(queryOf(FRIDAY)).get(0).getStatus())
                .isEqualTo(SendStatus.RESENT);
        Mockito.verify(estimateFormalBatchService)
                .recordOutcome(7788L, SendStatus.RESENT, "mail/retry.txt");
    }

    /**
     * 首次成功后的明确重发失败保留曾成功事实、原成功时间与正文，巡检不再次发送
     */
    @Test
    @DisplayName("重发失败保留成功事实且巡检不误判漏发")
    void resendFailureKeepsSuccessFact() {
        EstimateFormalBatch batch = new EstimateFormalBatch();
        batch.setTradeDate(FRIDAY);
        batch.setComputedAt(FRIDAY.atTime(14, 45));
        batch.setResultJson("{}");
        batch.setSendStatus(SendStatus.PENDING);
        batch.setAttemptCount(0);
        estimateFormalBatchMapper.insertSelective(batch);
        PointOutcome first = PointOutcome.ok("首次成功");
        first.setContentPath("mail/first.txt");
        Mockito.when(taskOutcomeDispatcher.dispatch(SendPoint.PRE_CLOSE, FRIDAY, false)).thenReturn(first);
        orchestrator.triggerManually(SendPoint.PRE_CLOSE, FRIDAY, false);
        SendRecordVO success = sendRecordService.listSendRecord(queryOf(FRIDAY)).get(0);
        assertThat(success.getEverSucceeded()).isTrue();
        assertThat(success.getAttemptCount()).isEqualTo(1);
        LocalDateTime firstSentAt = success.getSentTime();

        PointOutcome failedDelivery = PointOutcome.fail("SMTP 重发超时");
        failedDelivery.setContentPath("mail/failed.txt");
        Mockito.when(taskOutcomeDispatcher.dispatchHistorical(SendPoint.PRE_CLOSE, FRIDAY, true))
                .thenReturn(failedDelivery);
        PointOutcome failed = orchestrator.redeliver(SendPoint.PRE_CLOSE, FRIDAY);

        assertThat(failed.isSuccess()).isFalse();
        SendRecordVO afterFailure = sendRecordService.listSendRecord(queryOf(FRIDAY)).get(0);
        assertThat(afterFailure.getStatus()).isEqualTo(SendStatus.FAILED);
        assertThat(afterFailure.getFailReason()).contains("重发超时");
        assertThat(afterFailure.getEverSucceeded()).isTrue();
        assertThat(afterFailure.getSentTime()).isEqualTo(firstSentAt);
        assertThat(afterFailure.getContentPath()).isEqualTo("mail/first.txt");
        assertThat(afterFailure.getLastAttemptContentPath()).isEqualTo("mail/failed.txt");
        assertThat(afterFailure.getAttemptCount()).isEqualTo(2);
        TaskPointStatusVO overview = orchestrator.overview(FRIDAY).getItems().stream()
                .filter(item -> item.getPoint() == SendPoint.PRE_CLOSE).findFirst().orElseThrow();
        assertThat(overview.getStatusLabel()).isEqualTo("重发失败（曾成功）");
        assertThat(overview.getOverdue()).isFalse();

        orchestrator.runCatchUp(FRIDAY, FRIDAY.atTime(15, 0));

        Mockito.verify(taskOutcomeDispatcher).dispatch(SendPoint.PRE_CLOSE, FRIDAY, false);
        Mockito.verify(taskOutcomeDispatcher).dispatchHistorical(SendPoint.PRE_CLOSE, FRIDAY, true);
    }

    /**
     * 构造发送台账查询
     *
     * @param date 查询日期
     * @return 查询请求
     */
    private SendRecordQueryRequest queryOf(LocalDate date) {
        SendRecordQueryRequest query = new SendRecordQueryRequest();
        query.setSendDate(date);
        return query;
    }

    /**
     * 手动触发后留痕落到「已补发」，页面能查到该时点已发送
     */
    @Test
    @DisplayName("手动触发后页面能查到该时点已发送")
    void manualTriggerLeavesRecord() {
        orchestrator.triggerManually(SendPoint.PRE_CLOSE, FRIDAY, false);

        TaskOverviewVO overview = orchestrator.overview(FRIDAY);
        TaskPointStatusVO preClose = overview.getItems().stream()
                .filter(item -> item.getPoint() == SendPoint.PRE_CLOSE)
                .findFirst().orElseThrow();
        assertThat(preClose.getStatus()).isEqualTo(SendStatus.RESENT);
        assertThat(preClose.getStatusLabel()).isEqualTo("已补发");
        assertThat(preClose.getSentTime()).isNotNull();
        assertThat(preClose.getOverdue()).isFalse();
        assertThat(overview.getSentCount()).isEqualTo(1);
    }

    /**
     * 产出失败时留痕记失败并带原因，页面标「未送达」
     */
    @Test
    @DisplayName("产出失败时留痕记失败并带原因")
    void failureLeavesReason() {
        Mockito.when(taskOutcomeDispatcher.dispatch(SendPoint.PRE_CLOSE, FRIDAY, false))
                .thenReturn(PointOutcome.fail("SMTP 认证失败"));
        orchestrator.triggerManually(SendPoint.PRE_CLOSE, FRIDAY, false);

        SendRecordQueryRequest query = new SendRecordQueryRequest();
        query.setSendDate(FRIDAY);
        List<SendRecordVO> rows = sendRecordService.listSendRecord(query);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStatus()).isEqualTo(SendStatus.FAILED);
        assertThat(rows.get(0).getFailReason()).isEqualTo("SMTP 认证失败");
        assertThat(rows.get(0).getSentTime()).isNull();
    }

    /**
     * 定时发送成功后把正式批次记为已发送并保存正文路径
     */
    @Test
    @DisplayName("正式批次回写定时发送成功")
    void formalOutcomeRecordedAfterScheduledSend() {
        PointOutcome outcome = PointOutcome.ok("产出成功");
        outcome.setFormalBatchId("7788");
        outcome.setContentPath("mail/pre-close.txt");
        Mockito.when(taskOutcomeDispatcher.dispatch(SendPoint.PRE_CLOSE, FRIDAY, false)).thenReturn(outcome);
        Mockito.when(estimateFormalBatchService.recordOutcome(7788L, SendStatus.SENT, "mail/pre-close.txt"))
                .thenReturn(true);

        orchestrator.fireAt(SendPoint.PRE_CLOSE, preCloseDue());

        Mockito.verify(estimateFormalBatchService)
                .recordOutcome(7788L, SendStatus.SENT, "mail/pre-close.txt");
    }

    /**
     * 发信失败时把正式批次记为失败，不伪造发送时间
     */
    @Test
    @DisplayName("正式批次回写发送失败")
    void formalOutcomeRecordedAsFailed() {
        PointOutcome outcome = PointOutcome.fail("SMTP 认证失败");
        outcome.setFormalBatchId("7788");
        Mockito.when(taskOutcomeDispatcher.dispatch(SendPoint.PRE_CLOSE, FRIDAY, false)).thenReturn(outcome);

        orchestrator.triggerManually(SendPoint.PRE_CLOSE, FRIDAY, false);

        Mockito.verify(estimateFormalBatchService).recordOutcome(7788L, SendStatus.FAILED, null);
    }

    /**
     * 同一时点重复触发不新增行，靠「日期 + 时点」唯一索引覆盖原记录
     */
    @Test
    @DisplayName("同一时点重复触发只保留一条留痕")
    void repeatedTriggerKeepsSingleRow() {
        orchestrator.triggerManually(SendPoint.PRE_CLOSE, FRIDAY, false);
        orchestrator.triggerManually(SendPoint.PRE_CLOSE, FRIDAY, false);

        SendRecordQueryRequest query = new SendRecordQueryRequest();
        query.setSendDate(FRIDAY);
        assertThat(sendRecordService.listSendRecord(query)).hasSize(1);
    }

    /**
     * 跨过时点后再触发，补跑把当日缺口补上，这是本条最核心的验收点
     */
    @Test
    @DisplayName("跨过时点后补跑生效")
    void catchUpAfterMissedPoint() {
        LocalDateTime afterDue = preCloseDue().plusMinutes(5);
        int count = orchestrator.runCatchUp(FRIDAY, afterDue);

        assertThat(count).isEqualTo(1);
        SendRecordQueryRequest query = new SendRecordQueryRequest();
        query.setSendDate(FRIDAY);
        List<SendRecordVO> rows = sendRecordService.listSendRecord(query);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getSendPoint()).isEqualTo(SendPoint.PRE_CLOSE);
        assertThat(rows.get(0).getStatus()).isEqualTo(SendStatus.RESENT);
    }

    /**
     * 已补过的时点再跑一次补跑不再重复发送
     */
    @Test
    @DisplayName("补跑不会重复发送已成功的时点")
    void catchUpIsIdempotent() {
        LocalDateTime afterDue = preCloseDue().plusMinutes(5);
        assertThat(orchestrator.runCatchUp(FRIDAY, afterDue)).isEqualTo(1);
        assertThat(orchestrator.runCatchUp(FRIDAY, afterDue)).isZero();
    }

    /**
     * 超过补跑时效窗口的漏跑不再补发，避免收盘后补一封过期提醒
     */
    @Test
    @DisplayName("超过补跑窗口的时点不再补发")
    void stalePointNotCaughtUp() {
        LocalDateTime wayLate = preCloseDue().plusMinutes(taskProperties.getCatchUpWindowMinutes() + 1);
        assertThat(orchestrator.runCatchUp(FRIDAY, wayLate)).isZero();
    }

    /**
     * 非交易日补跑不产出，手动触发也被拒绝
     */
    @Test
    @DisplayName("非交易日既不补跑也不允许手动触发")
    void nonTradingDayRejected() {
        LocalDate saturday = LocalDate.of(2026, 10, 31);
        assertThat(orchestrator.runCatchUp(saturday, LocalDateTime.of(2026, 10, 31, 14, 35))).isZero();
        assertThatThrownBy(() -> orchestrator.triggerManually(SendPoint.PRE_CLOSE, saturday, false))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode())
                        .isEqualTo(HttpsCodeEnum.PARAMS_ERROR.getCode()));
    }

    /**
     * 时钟跳变后触发被跳过，但留痕里写明原因，页面上能看出「这一封为什么没发」
     */
    @Test
    @DisplayName("时钟跳变后当次触发被跳过并留下原因")
    void clockJumpSkipsTriggerWithReason() {
        Mockito.when(clockGuard.sample(ArgumentMatchers.any()))
                .thenReturn(java.util.Optional.of(new ClockGuard.ClockJump(3600, true)));
        orchestrator.fireAt(SendPoint.PRE_CLOSE, preCloseDue());

        SendRecordQueryRequest query = new SendRecordQueryRequest();
        query.setSendDate(FRIDAY);
        List<SendRecordVO> rows = sendRecordService.listSendRecord(query);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStatus()).isEqualTo(SendStatus.FAILED);
        assertThat(rows.get(0).getFailReason()).contains("时钟").contains("3600");
        Mockito.verify(taskOutcomeDispatcher, Mockito.never())
                .dispatch(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyBoolean());
    }

    /**
     * 定时触发路径在交易日的应发时刻执行一次，并记为「已发送」而不是「已补发」
     */
    @Test
    @DisplayName("定时到点触发的留痕记为已发送")
    void scheduledTriggerMarksSent() {
        orchestrator.fireAt(SendPoint.PRE_CLOSE, preCloseDue());

        SendRecordQueryRequest query = new SendRecordQueryRequest();
        query.setSendDate(FRIDAY);
        List<SendRecordVO> rows = sendRecordService.listSendRecord(query);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStatus()).isEqualTo(SendStatus.SENT);
        assertThat(rows.get(0).getSentTime()).isNotNull();
    }

    /**
     * 非交易日到点触发不产出，也不留下任何留痕
     */
    @Test
    @DisplayName("非交易日到点触发不产出")
    void scheduledTriggerSkippedOnWeekend() {
        orchestrator.fireAt(SendPoint.PRE_CLOSE, LocalDateTime.of(2026, 10, 31, 14, 30));

        SendRecordQueryRequest query = new SendRecordQueryRequest();
        query.setSendDate(LocalDate.of(2026, 10, 31));
        assertThat(sendRecordService.listSendRecord(query)).isEmpty();
    }

    /**
     * 总览里非交易日给出休市说明，不把四个时点全显示成失败
     */
    @Test
    @DisplayName("非交易日总览给出休市说明")
    void overviewExplainsNonTradingDay() {
        TaskOverviewVO overview = orchestrator.overview(LocalDate.of(2026, 10, 31));
        assertThat(overview.getTradingDay()).isFalse();
        assertThat(overview.getTradingDayNote()).contains("休市");
        assertThat(overview.getItems()).hasSize(4);
        assertThat(overview.getItems()).allSatisfy(item -> assertThat(item.getStatus()).isNull());
    }
}
