package com.lilac.config;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 基金业务时钟，统一使用调度配置的时区并支持测试替换
 */
@Component
public class FundClock {

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");

    private final Clock clock;

    /**
     * 按任务时区创建系统时钟，时区配置非法时退回上海时区
     *
     * @param taskProperties 任务配置
     */
    public FundClock(TaskProperties taskProperties) {
        ZoneId zone = DEFAULT_ZONE;
        if (taskProperties != null && taskProperties.getZone() != null && !taskProperties.getZone().isBlank()) {
            try {
                zone = ZoneId.of(taskProperties.getZone().trim());
            } catch (RuntimeException ignored) {
                zone = DEFAULT_ZONE;
            }
        }
        this.clock = Clock.system(zone);
    }

    /**
     * 取业务时区的当前日期
     *
     * @return 当前日期
     */
    public LocalDate today() {
        return LocalDate.now(clock);
    }

    /**
     * 取业务时区的当前时刻
     *
     * @return 当前时刻
     */
    public LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    /**
     * 取当前瞬间
     *
     * @return 当前瞬间
     */
    public Instant instant() {
        return clock.instant();
    }

    /**
     * 取业务时区
     *
     * @return 时区
     */
    public ZoneId zone() {
        return clock.getZone();
    }
}
