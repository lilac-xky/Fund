package com.lilac.adapter.alipay;

import com.lilac.config.TaskProperties;
import com.lilac.config.FundClock;
import com.lilac.domain.entity.FundNetWorth;
import com.lilac.mapper.FundNetWorthMapper;
import com.lilac.task.TradingDayCalendar;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 基金交易日判定，交易日历取自库内全部净值日的并集，配置的节假日清单作为补充
 */
@Slf4j
@Component
public class TradingDayResolver {

    /**
     * 基金申赎确认的分界时刻，这个点之后下单按下一交易日净值算
     */
    private static final LocalTime CUTOFF = LocalTime.of(15, 0);

    /**
     * 净值日集合的缓存有效期，避免逐行判定都去查一次库
     */
    private static final Duration CACHE_TTL = Duration.ofMinutes(10);

    /**
     * 向前向后搜索最多推进的自然日数，覆盖最长的长假
     */
    private static final int MAX_STEPS = 20;

    @Resource
    private FundNetWorthMapper fundNetWorthMapper;

    @Resource
    private TaskProperties taskProperties;

    @Resource
    private TradingDayCalendar tradingDayCalendar;

    @Resource
    private FundClock fundClock;

    private volatile Set<LocalDate> cachedDays = Set.of();

    private volatile Instant cachedAt = Instant.EPOCH;

    /**
     * 无库环境下的构造：只按周末与配置的节假日判定，供离线解析与单元测试使用
     *
     * <p>不重写 {@link #isTradingDay}，让净值日集合为空从而自然走 {@code fallbackIsTradingDay}，
     * 否则节假日清单会被绕过。</p>
     *
     * @return 只认周末与节假日的判定器
     */
    public static TradingDayResolver weekendOnly() {
        return new TradingDayResolver();
    }

    /**
     * 判断是否为交易日，净值库覆盖不到的日期退回「非周末且不在节假日清单」
     *
     * @param date 日期
     * @return 交易日返回 true
     */
    public boolean isTradingDay(LocalDate date) {
        if (date == null) {
            return false;
        }
        Predicate<LocalDate> known = tradingDaySet();
        LocalDate min = rangeMin();
        LocalDate max = rangeMax();
        if (min == null || date.isBefore(min) || date.isAfter(max)) {
            return fallbackIsTradingDay(date);
        }
        return known.test(date);
    }

    /**
     * 取指定日期当日或之后最近的交易日
     *
     * @param date 起始日期
     * @return 交易日，无法推进时返回起始日期本身
     */
    public LocalDate onOrAfter(LocalDate date) {
        return shiftToTradingDay(date, 0);
    }

    /**
     * 取指定日期之后最近的一个交易日，至少推进一步
     *
     * @param date 起始日期
     * @return 交易日
     */
    public LocalDate nextTradingDay(LocalDate date) {
        return date == null ? null : shiftToTradingDay(date.plusDays(1), 0);
    }

    /**
     * 按 15 点口径把下单日换算成成交净值日，周末与节假日一并顺延
     *
     * @param orderDate 下单日
     * @param orderTime 下单时刻，为空时按当日处理
     * @return 成交净值日
     */
    public LocalDate confirmDateOf(LocalDate orderDate, LocalTime orderTime) {
        if (orderDate == null) {
            return null;
        }
        LocalDate base = onOrAfter(orderDate);
        if (orderTime == null || orderTime.isBefore(CUTOFF)) {
            return base;
        }
        return nextTradingDay(base);
    }

    /**
     * 往未来找最近的交易日，最多推进 {@link #MAX_STEPS} 天
     *
     * @param date  起始日期
     * @param start 已推进的天数，内部递归用
     * @return 交易日，找不到时返回起始日期
     */
    private LocalDate shiftToTradingDay(LocalDate date, int start) {
        if (date == null) {
            return null;
        }
        LocalDate cursor = date;
        for (int step = start; step <= MAX_STEPS; step++) {
            if (isTradingDay(cursor)) {
                return cursor;
            }
            cursor = cursor.plusDays(1);
        }
        return date;
    }

    /**
     * 净值库覆盖不到时的退路：排除周末与配置的节假日
     *
     * @param date 日期
     * @return 交易日返回 true
     */
    private boolean fallbackIsTradingDay(LocalDate date) {
        TradingDayCalendar calendar = tradingDayCalendar == null
                ? new TradingDayCalendar(taskProperties) : tradingDayCalendar;
        return calendar.isTradingDay(date);
    }

    /**
     * 取净值日集合包装成判定函数，带短时缓存
     *
     * @return 判定函数
     */
    private Predicate<LocalDate> tradingDaySet() {
        Instant now = fundClock == null ? Instant.now() : fundClock.instant();
        if (cachedDays.isEmpty() || Duration.between(cachedAt, now).compareTo(CACHE_TTL) >= 0) {
            Set<LocalDate> days = loadTradingDays();
            if (!days.isEmpty()) {
                cachedDays = days;
                cachedAt = now;
            }
        }
        Set<LocalDate> snapshot = cachedDays;
        return snapshot::contains;
    }

    /**
     * 取已加载的净值日集合的最小值，集合为空时返回 null
     *
     * @return 起始日期
     */
    private LocalDate rangeMin() {
        return cachedDays.isEmpty() ? null : Collections.min(cachedDays);
    }

    /**
     * 取已加载的净值日集合的最大值，集合为空时返回 null
     *
     * @return 结束日期
     */
    private LocalDate rangeMax() {
        return cachedDays.isEmpty() ? null : Collections.max(cachedDays);
    }

    /**
     * 从库里加载全部净值日，只取日期列并去重
     *
     * @return 净值日集合，失败时返回已缓存的集合
     */
    private Set<LocalDate> loadTradingDays() {
        if (fundNetWorthMapper == null) {
            return Set.of();
        }
        Set<LocalDate> days = new HashSet<>();
        try {
            List<FundNetWorth> rows = fundNetWorthMapper.selectListByQuery(QueryWrapper.create()
                    .select(FundNetWorth::getNetWorthDate)
                    .groupBy(FundNetWorth::getNetWorthDate));
            for (FundNetWorth row : rows) {
                if (row.getNetWorthDate() != null) {
                    days.add(row.getNetWorthDate());
                }
            }
        } catch (RuntimeException e) {
            // 判定失败不该让账单导入整体失败，退回周末口径并留痕
            log.warn("净值日加载失败，交易日判定退回周末口径：{}", e.getMessage());
            return cachedDays;
        }
        return days;
    }
}
