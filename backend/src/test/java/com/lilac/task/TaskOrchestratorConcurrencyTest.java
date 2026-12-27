package com.lilac.task;

import com.lilac.config.FundClock;
import com.lilac.config.TaskProperties;
import com.lilac.enums.SendPoint;
import com.lilac.service.EstimateFormalBatchService;
import com.lilac.service.NetWorthReadinessService;
import com.lilac.task.model.PointOutcome;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 正式任务并发测试，验证定时、手动与补跑同时到达只产生一次投递
 */
class TaskOrchestratorConcurrencyTest {

    /**
     * 三个线程用同步屏障同时进入，固定分段锁必须只放行一个发送者
     *
     * @throws Exception 并发测试异常
     */
    @Test
    @DisplayName("定时手动补跑并发只投递一次")
    void concurrentFormalTriggersSendOnce() throws Exception {
        LocalDate date = LocalDate.of(2026, 11, 2);
        TaskProperties properties = mock(TaskProperties.class);
        when(properties.isEnabled()).thenReturn(true);
        when(properties.isSchedulerEnabled()).thenReturn(true);
        TradingCalendar calendar = mock(TradingCalendar.class);
        when(calendar.isTradingDay(date)).thenReturn(true);
        when(calendar.scheduleOf(SendPoint.PRE_CLOSE)).thenReturn(new TradingCalendar.PointSchedule(
                SendPoint.PRE_CLOSE, LocalTime.of(14, 45), "0 45 14 * * MON-FRI"));
        when(calendar.withinCatchUpWindow(any(), eq(date), any())).thenReturn(true);
        ClockGuard clockGuard = mock(ClockGuard.class);
        when(clockGuard.inGuardWindow(any())).thenReturn(false);
        when(clockGuard.sample(any())).thenReturn(Optional.empty());
        SendLedger ledger = mock(SendLedger.class);
        AtomicBoolean sent = new AtomicBoolean();
        AtomicInteger dispatchCount = new AtomicInteger();
        AtomicInteger successCount = new AtomicInteger();
        when(ledger.alreadySent(eq(date), eq(SendPoint.PRE_CLOSE))).thenAnswer(invocation -> sent.get());
        when(ledger.alreadyFailed(eq(date), eq(SendPoint.PRE_CLOSE))).thenReturn(false);
        doAnswer(invocation -> {
            sent.set(true);
            successCount.incrementAndGet();
            return true;
        }).when(ledger).markSent(eq(date), eq(SendPoint.PRE_CLOSE), any(), any());
        TaskOutcomeDispatcher dispatcher = mock(TaskOutcomeDispatcher.class);
        when(dispatcher.dispatch(eq(SendPoint.PRE_CLOSE), eq(date), anyBoolean())).thenAnswer(invocation -> {
            dispatchCount.incrementAndGet();
            return PointOutcome.ok("sent");
        });
        FundClock fundClock = mock(FundClock.class);
        when(fundClock.now()).thenReturn(date.atTime(14, 45));
        when(fundClock.today()).thenReturn(date);
        TaskOrchestrator orchestrator = new TaskOrchestrator(properties, calendar, clockGuard, ledger, dispatcher,
                mock(com.lilac.mail.MailArchive.class), mock(NetWorthReadinessService.class),
                mock(EstimateFormalBatchService.class), fundClock, mock(FormalTaskPolicy.class));
        CyclicBarrier barrier = new CyclicBarrier(3);
        List<Future<?>> futures = new ArrayList<>();
        var pool = Executors.newFixedThreadPool(3);
        try {
            futures.add(pool.submit(() -> {
                barrier.await();
                return orchestrator.triggerManually(SendPoint.PRE_CLOSE, date, false);
            }));
            futures.add(pool.submit(() -> {
                barrier.await();
                orchestrator.fireAt(SendPoint.PRE_CLOSE, date.atTime(14, 45));
                return null;
            }));
            futures.add(pool.submit(() -> {
                barrier.await();
                orchestrator.runCatchUp(date, date.atTime(14, 50));
                return null;
            }));
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(dispatchCount).hasValue(1);
        assertThat(successCount).hasValue(1);
        assertThat(sent).isTrue();
    }
}
