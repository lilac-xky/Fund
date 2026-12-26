package com.lilac.task;

import com.lilac.config.TaskProperties;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;

/**
 * 共享交易日历，统一周末、节假日与前后交易日的判定
 */
@Component
public class TradingDayCalendar {

    private static final int SEARCH_DAYS = 31;

    private final TaskProperties taskProperties;

    /**
     * 注入交易日配置
     *
     * @param taskProperties 任务配置
     */
    public TradingDayCalendar(TaskProperties taskProperties) {
        this.taskProperties = taskProperties;
    }

    /**
     * 判断是否为交易日，周末和配置的节假日都不交易
     *
     * @param date 日期
     * @return 交易日返回 true
     */
    public boolean isTradingDay(LocalDate date) {
        if (date == null) {
            return false;
        }
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY && !isHoliday(date);
    }

    /**
     * 判断是否为配置的额外节假日
     *
     * @param date 日期
     * @return 节假日返回 true
     */
    public boolean isHoliday(LocalDate date) {
        if (date == null || taskProperties == null || taskProperties.getHolidays() == null) {
            return false;
        }
        String target = date.toString();
        return taskProperties.getHolidays().stream()
                .anyMatch(item -> item != null && target.equals(item.trim()));
    }

    /**
     * 取当日或之后最近的交易日
     *
     * @param date 起始日期
     * @return 交易日，找不到时返回起始日期
     */
    public LocalDate onOrAfter(LocalDate date) {
        return shift(date, 1);
    }

    /**
     * 取当日或之前最近的交易日
     *
     * @param date 起始日期
     * @return 交易日，找不到时返回起始日期
     */
    public LocalDate onOrBefore(LocalDate date) {
        return shift(date, -1);
    }

    /**
     * 取严格晚于当日的最近交易日
     *
     * @param date 起始日期
     * @return 下一交易日
     */
    public LocalDate nextTradingDay(LocalDate date) {
        return date == null ? null : shift(date.plusDays(1), 1);
    }

    /**
     * 取严格早于当日的最近交易日
     *
     * @param date 起始日期
     * @return 上一交易日
     */
    public LocalDate previousTradingDay(LocalDate date) {
        return date == null ? null : shift(date.minusDays(1), -1);
    }

    /**
     * 沿指定方向寻找交易日，最多搜索一个月
     *
     * @param date      起始日期
     * @param direction 搜索方向
     * @return 交易日，找不到时返回起始日期
     */
    private LocalDate shift(LocalDate date, int direction) {
        if (date == null) {
            return null;
        }
        LocalDate cursor = date;
        for (int step = 0; step <= SEARCH_DAYS; step++) {
            if (isTradingDay(cursor)) {
                return cursor;
            }
            cursor = cursor.plusDays(direction);
        }
        return date;
    }
}
