package com.lilac.adapter.alipay;

import com.lilac.config.TaskProperties;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 交易日判定的回归：15 点口径、周末顺延、节假日清单
 */
class TradingDayResolverTest {

    /**
     * 造一个只认周末与节假日清单的判定器
     *
     * @param holidays 节假日清单
     * @return 判定器
     */
    private TradingDayResolver resolver(String... holidays) {
        TradingDayResolver resolver = TradingDayResolver.weekendOnly();
        TaskProperties properties = new TaskProperties();
        properties.setHolidays(List.of(holidays));
        ReflectionTestUtils.setField(resolver, "taskProperties", properties);
        return resolver;
    }

    /**
     * 周末不是交易日，工作日是
     */
    @Test
    void weekendIsNotTradingDay() {
        TradingDayResolver resolver = resolver();
        // 2026-05-30 周六、2026-03-29 周日
        assertThat(resolver.isTradingDay(LocalDate.of(2026, 5, 30))).isFalse();
        assertThat(resolver.isTradingDay(LocalDate.of(2026, 3, 29))).isFalse();
        assertThat(resolver.isTradingDay(LocalDate.of(2026, 5, 29))).isTrue();
    }

    /**
     * 工作日下单碰上周末，确认日必须顺延到周一
     */
    @Test
    void weekendOrderRollsToMonday() {
        TradingDayResolver resolver = resolver();
        // 周六 14:22 下单，15 点前，仍要顺延到下周一
        assertThat(resolver.confirmDateOf(LocalDate.of(2026, 5, 30), LocalTime.of(14, 22)))
                .isEqualTo(LocalDate.of(2026, 6, 1));
        // 周日 13:06 下单
        assertThat(resolver.confirmDateOf(LocalDate.of(2026, 3, 29), LocalTime.of(13, 6)))
                .isEqualTo(LocalDate.of(2026, 3, 30));
    }

    /**
     * 15 点前取当日，15 点后顺延到下一交易日
     */
    @Test
    void cutoffAtFifteen() {
        TradingDayResolver resolver = resolver();
        LocalDate friday = LocalDate.of(2026, 10, 23);
        assertThat(resolver.confirmDateOf(friday, LocalTime.of(14, 59))).isEqualTo(friday);
        assertThat(resolver.confirmDateOf(friday, LocalTime.of(15, 0)))
                .isEqualTo(LocalDate.of(2026, 10, 26));
        // 只有日期没有时刻时按当日处理
        assertThat(resolver.confirmDateOf(friday, null)).isEqualTo(friday);
    }

    /**
     * 配置的节假日不参与交易，前后都要绕开
     */
    @Test
    void holidayIsSkipped() {
        TradingDayResolver resolver = resolver("2026-10-01", "2026-10-02", "2026-10-05",
                "2026-10-06", "2026-10-07");
        assertThat(resolver.isTradingDay(LocalDate.of(2026, 10, 1))).isFalse();
        // 9-30 15 点后下单，跳过国庆落到 10-08
        assertThat(resolver.confirmDateOf(LocalDate.of(2026, 9, 30), LocalTime.of(15, 30)))
                .isEqualTo(LocalDate.of(2026, 10, 8));
    }

    /**
     * 下一交易日至少推进一步，当日是交易日也不返回当日
     */
    @Test
    void nextTradingDayAlwaysMoves() {
        TradingDayResolver resolver = resolver();
        LocalDate friday = LocalDate.of(2026, 10, 23);
        assertThat(resolver.nextTradingDay(friday)).isEqualTo(LocalDate.of(2026, 10, 26));
        // 周五的下一个是周一，周末的下一个也是周一
        assertThat(resolver.nextTradingDay(LocalDate.of(2026, 10, 24)))
                .isEqualTo(LocalDate.of(2026, 10, 26));
    }

    /**
     * 当日或之后的交易日：当日就是交易日时返回当日
     */
    @Test
    void onOrAfterKeepsSameDay() {
        TradingDayResolver resolver = resolver();
        LocalDate friday = LocalDate.of(2026, 10, 23);
        assertThat(resolver.onOrAfter(friday)).isEqualTo(friday);
        assertThat(resolver.onOrAfter(LocalDate.of(2026, 10, 24)))
                .isEqualTo(LocalDate.of(2026, 10, 26));
    }
}
