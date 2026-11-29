package com.lilac.service.impl;

import com.lilac.adapter.model.FundNetWorthPoint;
import com.lilac.domain.entity.FundNetWorth;
import com.lilac.mapper.FundNetWorthMapper;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 净值增量写入测试，重点是「同一日期重复写入不报重复键」
 */
@SpringBootTest
class FundNetWorthServiceTest {

    private static final String CODE = "T012118";

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 27);

    @Autowired
    private FundNetWorthServiceImpl fundNetWorthService;

    @Autowired
    private FundNetWorthMapper fundNetWorthMapper;

    /**
     * 清掉该测试代码的历史行，避免用例间互相影响；不套事务，否则并发用例会被行锁卡死
     */
    @BeforeEach
    void setUp() {
        cleanUp();
    }

    /**
     * 用例结束再清一次，不给库里留测试数据
     */
    @AfterEach
    void tearDown() {
        cleanUp();
    }

    /**
     * 删掉该测试代码的全部净值行
     */
    private void cleanUp() {
        fundNetWorthMapper.deleteByQuery(QueryWrapper.create().eq(FundNetWorth::getFundCode, CODE));
    }

    /**
     * 首次全量写入，等价于新基金第一次抓净值
     */
    @Test
    @DisplayName("首次写入全量净值")
    void savesFullSeriesFirstTime() {
        int added = fundNetWorthService.saveIncremental(CODE, series(3, TODAY));

        assertThat(added).isEqualTo(3);
        assertThat(count()).isEqualTo(3);
    }

    /**
     * 同一份数据重复写入不得抛重复键，且不产生新行；这正是 PROD 里踩到的
     * Duplicate entry '012118-2026-11-27' for key 'fund_net_worth.ukNetWorthFundDate'
     */
    @Test
    @DisplayName("同一净值重复写入不报重复键")
    void repeatedWriteIsIdempotent() {
        fundNetWorthService.saveIncremental(CODE, series(3, TODAY));

        int added = fundNetWorthService.saveIncremental(CODE, series(3, TODAY));

        assertThat(added).isZero();
        assertThat(count()).isEqualTo(3);
    }

    /**
     * 上游一天内追加了更新的净值时只补新增的那一条，老数据不动
     */
    @Test
    @DisplayName("增量只补库内最大日期之后的新点")
    void appendsOnlyNewerPoints() {
        fundNetWorthService.saveIncremental(CODE, series(2, TODAY.minusDays(1)));

        int added = fundNetWorthService.saveIncremental(CODE, series(3, TODAY));

        assertThat(added).isEqualTo(1);
        assertThat(count()).isEqualTo(3);
        assertThat(fundNetWorthService.latestDate(CODE)).isEqualTo(TODAY);
    }

    /**
     * 上游同一天重复下发（净值更正）时按日期去重，不撞唯一索引
     */
    @Test
    @DisplayName("同日重复点去重后只写一条")
    void duplicateDatesInPayloadCollapse() {
        List<FundNetWorthPoint> points = new ArrayList<>();
        points.add(new FundNetWorthPoint(TODAY, new BigDecimal("1.1000"), new BigDecimal("0.1")));
        points.add(new FundNetWorthPoint(TODAY, new BigDecimal("1.1000"), new BigDecimal("0.1")));

        int added = fundNetWorthService.saveIncremental(CODE, points);

        assertThat(added).isEqualTo(1);
        assertThat(count()).isEqualTo(1);
    }

    /**
     * 并发抓同一只基金时（盘中采样、持仓页刷新、晚间校准同时发生）不得抛重复键
     */
    @Test
    @DisplayName("并发写入同一基金不报重复键")
    void concurrentWritesCollapseToOneRow() throws Exception {
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger failures = new AtomicInteger();
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        fundNetWorthService.saveIncremental(CODE, series(3, TODAY));
                    } catch (RuntimeException e) {
                        failures.incrementAndGet();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        // 任何一次写入都不该因为唯一索引失败
        assertThat(failures.get()).isZero();
        assertThat(count()).isEqualTo(3);
    }

    /**
     * 造一段从 start 往回连续 days 天的净值
     *
     * @param days  天数
     * @param start 最新日期
     * @return 净值序列，按日期升序
     */
    private List<FundNetWorthPoint> series(int days, LocalDate start) {
        List<FundNetWorthPoint> points = new ArrayList<>(days);
        for (int i = days - 1; i >= 0; i--) {
            points.add(new FundNetWorthPoint(start.minusDays(i),
                    new BigDecimal("1.0000").add(new BigDecimal("0.0100").multiply(BigDecimal.valueOf(days - i))),
                    new BigDecimal("0.10")));
        }
        return points;
    }

    /**
     * 统计该测试代码已入库行数
     *
     * @return 行数
     */
    private long count() {
        return fundNetWorthMapper.selectCountByQuery(QueryWrapper.create().eq(FundNetWorth::getFundCode, CODE));
    }
}
