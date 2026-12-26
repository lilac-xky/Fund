package com.lilac.domain;

import com.lilac.config.FundClock;
import com.lilac.config.TaskProperties;
import com.lilac.domain.holding.HoldingPortfolioQuery;
import com.lilac.task.TradingDayCalendar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 持仓净值预期日期边界测试，核对 20:00 与节假日回退
 */
class HoldingNetWorthExpectedDateTest {

    private HoldingPortfolioQuery service;
    private FundClock fundClock;

    /**
     * 装配只有时钟与日历需要工作的持仓服务
     */
    @BeforeEach
    void setUp() {
        TaskProperties properties = new TaskProperties();
        properties.setHolidays(List.of("2026-10-01", "2026-10-02", "2026-10-05",
                "2026-10-06", "2026-10-07"));
        fundClock = mock(FundClock.class);
        service = new HoldingPortfolioQuery();
        ReflectionTestUtils.setField(service, "fundClock", fundClock);
        ReflectionTestUtils.setField(service, "tradingDayCalendar", new TradingDayCalendar(properties));
    }

    /**
     * 20:00 前及整点期望上一交易日，整点后再期望当日；长假后回到最近交易日
     */
    @Test
    @DisplayName("20:00边界与长假后的净值预期")
    void expectedDateRespectsPublishTimeAndHoliday() {
        LocalDate octoberFirst = LocalDate.of(2026, 10, 1);
        LocalDate previous = LocalDate.of(2026, 9, 30);
        LocalDate afterHoliday = LocalDate.of(2026, 10, 8);

        when(fundClock.now()).thenReturn(octoberFirst.atTime(19, 59, 59));
        assertThat(expectedDate()).isEqualTo(previous);
        when(fundClock.now()).thenReturn(octoberFirst.atTime(20, 0));
        assertThat(expectedDate()).isEqualTo(previous);
        when(fundClock.now()).thenReturn(octoberFirst.atTime(20, 0, 1));
        assertThat(expectedDate()).isEqualTo(previous);
        when(fundClock.now()).thenReturn(afterHoliday.atTime(20, 0, 1));
        assertThat(expectedDate()).isEqualTo(afterHoliday);
    }

    /**
     * 周末在公布时刻后仍回退到周五
     */
    @Test
    @DisplayName("周末回退到上一交易日")
    void weekendFallsBackToFriday() {
        when(fundClock.now()).thenReturn(LocalDateTime.of(2026, 10, 31, 21, 0));

        assertThat(expectedDate()).isEqualTo(LocalDate.of(2026, 10, 30));
    }

    /**
     * 调用私有预期日期计算
     *
     * @return 应达净值日期
     */
    private LocalDate expectedDate() {
        return ReflectionTestUtils.invokeMethod(service, "expectedNetWorthDate");
    }
}
