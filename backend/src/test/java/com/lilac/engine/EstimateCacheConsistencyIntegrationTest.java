package com.lilac.engine;

import com.lilac.adapter.model.MarketQuote;
import com.lilac.adapter.model.MarketSymbol;
import com.lilac.adapter.model.QuoteStatus;
import com.lilac.adapter.quote.MarketQuoteAdapter;
import com.lilac.domain.dto.estimate.EstimateBatchRequest;
import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.dto.variety.VarietySaveRequest;
import com.lilac.domain.entity.Holding;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.vo.EstimateBatchVO;
import com.lilac.domain.vo.EstimateVO;
import com.lilac.enums.FundCategory;
import com.lilac.enums.VarietyType;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.HoldingMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.EstimateService;
import com.lilac.service.EstimateSnapshotService;
import com.lilac.service.FundSnapshotService;
import com.lilac.service.HoldingService;
import com.lilac.service.VarietyService;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

/**
 * 持仓提交后的预估一致性测试，用真实事务与缓存验证清仓不返回旧结果
 */
@SpringBootTest
class EstimateCacheConsistencyIntegrationTest {

    private static final String KEY_A = "ETF:159991";
    private static final String KEY_B = "ETF:159992";

    @Autowired
    private EstimateService estimateService;

    @Autowired
    private EstimateCache estimateCache;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private VarietyService varietyService;

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private HoldingMapper holdingMapper;

    @Autowired
    private HoldingChangeMapper holdingChangeMapper;

    @Autowired
    private VarietyMapper varietyMapper;

    @Autowired
    private RedissonClient redissonClient;

    @MockitoBean
    private MarketQuoteAdapter marketQuoteAdapter;

    @MockitoBean
    private FundSnapshotService fundSnapshotService;

    @MockitoBean
    private EstimateSnapshotService estimateSnapshotService;

    /**
     * 清理测试专用品种并准备两只持仓的固定行情
     */
    @BeforeEach
    void setUp() {
        cleanUp();
        saveVariety(KEY_A, "159991", "甲清仓测试ETF");
        saveVariety(KEY_B, "159992", "乙清仓测试ETF");
        buy(KEY_A, "1000");
        buy(KEY_B, "500");
        LocalDate today = LocalDate.now();
        when(marketQuoteAdapter.quotes(anyList())).thenReturn(Map.of(
                "sz159991", quoteOf("sz159991", "1.10", today),
                "sz159992", quoteOf("sz159992", "-0.35", today)));
    }

    /**
     * 清掉用例写入的持仓、变动、品种与缓存
     */
    @AfterEach
    void tearDown() {
        cleanUp();
    }

    /**
     * 清仓提交后缓存立即失效，首页重新取数不再返回已清仓品种
     */
    @Test
    @DisplayName("清仓提交后首页预估不再包含已清仓品种")
    void clearingPositionEvictsCachedEstimateAfterCommit() {
        EstimateBatchRequest full = new EstimateBatchRequest();
        full.setRefresh(Boolean.FALSE);
        EstimateBatchVO before = estimateService.estimateBatch(full);
        assertThat(before.getItems()).extracting(EstimateVO::getVarietyKey)
                .containsExactlyInAnyOrder(KEY_A, KEY_B);
        String versionBefore = estimateCache.currentVersion();
        assertThat(estimateCache.read(LocalDate.now(), versionBefore)).isPresent();

        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY_A);
        sell.setShares(new BigDecimal("1000"));
        holdingService.sell(sell);

        String versionAfter = estimateCache.currentVersion();
        assertThat(versionAfter).isNotEqualTo(versionBefore);
        assertThat(estimateCache.read(LocalDate.now(), versionAfter)).isEmpty();
        EstimateBatchVO after = estimateService.estimateBatch(full);
        assertThat(after.getRequested()).isEqualTo(before.getRequested() - 1);
        assertThat(after.getItems()).extracting(EstimateVO::getVarietyKey)
                .contains(KEY_B)
                .doesNotContain(KEY_A);
    }

    /**
     * 模拟真实旧请求暂停取价，持仓提交与新结果写入后旧请求才恢复
     */
    @Test
    void lateWriterCannotOverwriteCurrentVersion() throws Exception {
        LocalDate today = LocalDate.now();
        Map<String, MarketQuote> quotes = Map.of(
                "sz159991", quoteOf("sz159991", "1.10", today),
                "sz159992", quoteOf("sz159992", "-0.35", today));
        CountDownLatch oldRequestPaused = new CountDownLatch(1);
        CountDownLatch resumeOldRequest = new CountDownLatch(1);
        when(marketQuoteAdapter.quotes(anyList())).thenAnswer(invocation -> {
            if (invocation.<List<?>>getArgument(0).size() == 2) {
                oldRequestPaused.countDown();
                if (!resumeOldRequest.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("旧请求未获准恢复");
                }
            }
            return quotes;
        });

        String oldVersion = estimateCache.currentVersion();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var old = executor.submit(() -> estimateService.estimateBatch(null));
            try {
                assertThat(oldRequestPaused.await(10, TimeUnit.SECONDS)).isTrue();
                HoldingSellRequest sell = new HoldingSellRequest();
                sell.setVarietyKey(KEY_A);
                sell.setShares(new BigDecimal("1000"));
                holdingService.sell(sell);
                assertThat(estimateCache.currentVersion()).isNotEqualTo(oldVersion);
                assertThat(estimateService.estimateBatch(null).getItems()).extracting(EstimateVO::getVarietyKey)
                        .containsExactly(KEY_B);
            } finally {
                resumeOldRequest.countDown();
            }
            assertThat(old.get(10, TimeUnit.SECONDS).getItems()).extracting(EstimateVO::getVarietyKey)
                    .containsExactlyInAnyOrder(KEY_A, KEY_B);
        }
        assertThat(estimateService.estimateBatch(null).getItems()).extracting(EstimateVO::getVarietyKey)
                .containsExactly(KEY_B);
    }

    /**
     * 验证账本回滚时继续使用原版本缓存
     */
    @Test
    void rollingBackHoldingChangePreservesCacheVersion() {
        estimateService.estimateBatch(null);
        String version = estimateCache.currentVersion();
        transactionTemplate.executeWithoutResult(status -> {
            buy(KEY_A, "60");
            status.setRollbackOnly();
        });
        assertThat(estimateCache.currentVersion()).isEqualTo(version);
        assertThat(estimateCache.read(LocalDate.now(), version)).isPresent();
    }

    /**
     * 注册测试品种
     *
     * @param varietyKey 品种业务主键
     * @param code       基金代码
     * @param name       基金名称
     */
    private void saveVariety(String varietyKey, String code, String name) {
        VarietySaveRequest request = new VarietySaveRequest();
        request.setVarietyKey(varietyKey);
        request.setVarietyType(VarietyType.ETF);
        request.setVarietyCode(code);
        request.setVarietyName(name);
        request.setCategory(FundCategory.ETF);
        request.setConfirmed(Boolean.TRUE);
        varietyService.saveVariety(request);
    }

    /**
     * 写入测试持仓
     *
     * @param varietyKey 品种业务主键
     * @param shares     持有份额
     */
    private void buy(String varietyKey, String shares) {
        HoldingBuyRequest request = new HoldingBuyRequest();
        request.setVarietyKey(varietyKey);
        request.setShares(new BigDecimal(shares));
        request.setCostPrice(new BigDecimal("1.0000"));
        holdingService.buy(request);
    }

    /**
     * 构造固定交易日行情
     *
     * @param symbol  带市场前缀的代码
     * @param percent 涨跌幅，百分点
     * @param date    行情日期
     * @return 行情
     */
    private MarketQuote quoteOf(String symbol, String percent, LocalDate date) {
        MarketQuote quote = new MarketQuote();
        quote.setSymbol(MarketSymbol.of(symbol));
        quote.setChangePercent(new BigDecimal(percent));
        quote.setPrice(new BigDecimal("10.00"));
        quote.setPreviousClose(new BigDecimal("9.90"));
        quote.setTradeDate(date);
        quote.setStatus(QuoteStatus.OK);
        quote.setSource("stub");
        quote.setAdjusted(Boolean.TRUE);
        quote.setRealtime(Boolean.TRUE);
        return quote;
    }

    /**
     * 清理测试专用数据及预估缓存
     */
    private void cleanUp() {
        for (String key : List.of(KEY_A, KEY_B)) {
            holdingMapper.deleteByQuery(QueryWrapper.create().eq(Holding::getVarietyKey, key));
            holdingChangeMapper.deleteByQuery(QueryWrapper.create().eq(HoldingChange::getVarietyKey, key));
            varietyMapper.deleteByQuery(QueryWrapper.create().eq(Variety::getVarietyKey, key));
        }
        redissonClient.getKeys().deleteByPattern("fund:estimate:*");
    }
}
