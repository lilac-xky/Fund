package com.lilac.task;

import com.lilac.config.TaskProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 共享交易日历测试，核对周末、长假、跨年与前后交易日
 */
class TradingDayCalendarTest {

    /**
     * 国庆长假前后都跳到最近交易日，当日为交易日时保持当日
     */
    @Test
    @DisplayName("长假前后交易日判定")
    void longHolidaySkipsToNearestTradingDay() {
        TradingDayCalendar calendar = calendarOf("2026-10-01", "2026-10-02", "2026-10-05",
                "2026-10-06", "2026-10-07");
        LocalDate holiday = LocalDate.of(2026, 10, 1);
        LocalDate before = LocalDate.of(2026, 9, 30);
        LocalDate after = LocalDate.of(2026, 10, 8);

        assertThat(calendar.isTradingDay(holiday)).isFalse();
        assertThat(calendar.onOrAfter(holiday)).isEqualTo(after);
        assertThat(calendar.onOrBefore(holiday)).isEqualTo(before);
        assertThat(calendar.nextTradingDay(before)).isEqualTo(after);
        assertThat(calendar.previousTradingDay(after)).isEqualTo(before);
        assertThat(calendar.onOrAfter(after)).isEqualTo(after);
    }

    /**
     * 跨年时跳过节假日和周末，年前最后一个交易日与年后第一个交易日都能找到
     */
    @Test
    @DisplayName("跨年交易日判定")
    void yearBoundarySkipsWeekendAndHoliday() {
        TradingDayCalendar calendar = calendarOf("2026-12-31", "2027-01-01");
        LocalDate before = LocalDate.of(2026, 12, 30);
        LocalDate after = LocalDate.of(2027, 1, 4);

        assertThat(calendar.nextTradingDay(before)).isEqualTo(after);
        assertThat(calendar.previousTradingDay(after)).isEqualTo(before);
        assertThat(calendar.isTradingDay(LocalDate.of(2027, 1, 2))).isFalse();
        assertThat(calendar.isTradingDay(LocalDate.of(2027, 1, 3))).isFalse();
    }

    /**
     * 空日期与空白节假日项不影响判定
     */
    @Test
    @DisplayName("空值与空白配置安全处理")
    void nullAndBlankValuesAreSafe() {
        TaskProperties properties = new TaskProperties();
        properties.setHolidays(java.util.Arrays.asList(null, "  ", " 2026-10-01 "));
        TradingDayCalendar calendar = new TradingDayCalendar(properties);

        assertThat(calendar.isTradingDay(null)).isFalse();
        assertThat(calendar.onOrAfter(null)).isNull();
        assertThat(calendar.isHoliday(LocalDate.of(2026, 10, 1))).isTrue();
        assertThat(calendar.isHoliday(LocalDate.of(2026, 10, 2))).isFalse();
    }

    /**
     * 构造带节假日清单的交易日历
     *
     * @param holidays 节假日
     * @return 交易日历
     */
    private TradingDayCalendar calendarOf(String... holidays) {
        TaskProperties properties = new TaskProperties();
        properties.setHolidays(List.of(holidays));
        return new TradingDayCalendar(properties);
    }
}
