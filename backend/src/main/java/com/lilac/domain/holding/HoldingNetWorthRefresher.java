package com.lilac.domain.holding;

import com.lilac.config.FundClock;
import com.lilac.service.FundSnapshotService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 持仓净值按需刷新器，同一基金在节流窗口内最多拉一次上游
 */
@Slf4j
@Component
public class HoldingNetWorthRefresher {

    private static final long SYNC_THROTTLE_MINUTES = 30;

    private final Map<String, LocalDateTime> syncThrottle = new ConcurrentHashMap<>();

    @Resource
    private FundSnapshotService fundSnapshotService;

    @Resource
    private FundClock fundClock;

    /**
     * 按节流刷新净值增量，同一基金 30 分钟最多拉一次，失败也不反复重试
     *
     * @param fundCode 基金代码
     */
    public void refreshThrottled(String fundCode) {
        LocalDateTime now = fundClock.now();
        LocalDateTime next = syncThrottle.get(fundCode);
        if (next != null && next.isAfter(now)) {
            return;
        }
        syncThrottle.put(fundCode, now.plusMinutes(SYNC_THROTTLE_MINUTES));
        int added = fundSnapshotService.refreshNetWorth(fundCode);
        if (added >= 0) {
            log.info("持仓总览刷新净值 code={} 新增 {} 条", fundCode, added);
        }
        // 清掉过期节流项，避免长期驻留
        syncThrottle.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
    }
}
