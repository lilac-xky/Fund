package com.lilac.engine;

import com.lilac.adapter.model.MarketQuote;
import com.lilac.adapter.model.MarketSymbol;
import com.lilac.adapter.model.QuoteStatus;
import com.lilac.adapter.quote.MarketQuoteAdapter;
import com.lilac.config.FundClock;
import com.lilac.domain.dto.estimate.CalibrationRequest;
import com.lilac.domain.dto.estimate.EstimateBatchRequest;
import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.dto.variety.VarietySaveRequest;
import com.lilac.domain.entity.EstimateError;
import com.lilac.domain.entity.EstimateFormalBatch;
import com.lilac.domain.entity.EstimateGoldBeta;
import com.lilac.domain.entity.EstimateSnapshot;
import com.lilac.domain.entity.FundNetWorth;
import com.lilac.domain.vo.CalibrationItemVO;
import com.lilac.domain.vo.CalibrationResultVO;
import com.lilac.domain.vo.EstimateBatchVO;
import com.lilac.domain.vo.EstimateFormalBatchVO;
import com.lilac.domain.vo.EstimateVO;
import com.lilac.enums.FundCategory;
import com.lilac.enums.SendStatus;
import com.lilac.enums.VarietyType;
import com.lilac.exception.BusinessException;
import com.lilac.mapper.EstimateErrorMapper;
import com.lilac.mapper.EstimateFormalBatchMapper;
import com.lilac.mapper.EstimateGoldBetaMapper;
import com.lilac.mapper.EstimateSnapshotMapper;
import com.lilac.mapper.FundNetWorthMapper;
import com.lilac.mapper.HoldingMapper;
import com.lilac.service.EstimateCalibrationService;
import com.lilac.service.EstimateFormalBatchService;
import com.lilac.service.EstimateService;
import com.lilac.service.FundSnapshotService;
import com.lilac.service.HoldingService;
import com.lilac.service.VarietyService;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 正式预估批次回归，核对强制重算、结果复用、发送记录与校准输入
 */
@SpringBootTest
@Transactional
class EstimateFormalBatchIntegrationTest {

    private static final LocalDate TRADE_DATE = LocalDate.of(2026, 10, 28);
    private static final LocalDateTime BEFORE_CLOSE = TRADE_DATE.atTime(14, 45);
    private static final String KEY_A = "ETF:159981";
    private static final String KEY_B = "ETF:159982";

    @Autowired
    private EstimateFormalBatchService formalBatchService;

    @Autowired
    private EstimateService estimateService;

    @Autowired
    private EstimateCalibrationService calibrationService;

    @Autowired
    private VarietyService varietyService;

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private EstimateFormalBatchMapper batchMapper;

    @Autowired
    private EstimateSnapshotMapper snapshotMapper;

    @Autowired
    private EstimateErrorMapper errorMapper;

    @Autowired
    private EstimateGoldBetaMapper goldBetaMapper;

    @Autowired
    private FundNetWorthMapper netWorthMapper;

    @Autowired
    private HoldingMapper holdingMapper;

    @Autowired
    private RedissonClient redissonClient;

    @MockitoBean
    private FundClock fundClock;

    @MockitoBean
    private MarketQuoteAdapter marketQuoteAdapter;

    @MockitoBean
    private FundSnapshotService fundSnapshotService;

    /**
     * 清理共享表并准备两只持仓和固定开盘估价
     */
    @BeforeEach
    void setUp() {
        batchMapper.deleteByQuery(QueryWrapper.create().where("1 = 1"));
        snapshotMapper.deleteByQuery(QueryWrapper.create().where("1 = 1"));
        errorMapper.deleteByQuery(QueryWrapper.create().where("1 = 1"));
        goldBetaMapper.deleteByQuery(QueryWrapper.create().where("1 = 1"));
        holdingMapper.deleteByQuery(QueryWrapper.create().where("1 = 1"));
        redissonClient.getKeys().deleteByPattern("fund:estimate:*");
        when(fundClock.today()).thenReturn(TRADE_DATE);
        when(fundClock.now()).thenReturn(BEFORE_CLOSE);
        saveVariety(KEY_A, "159981", "甲正式批次ETF");
        saveVariety(KEY_B, "159982", "乙正式批次ETF");
        buy(KEY_A, "1000");
        buy(KEY_B, "500");
        when(marketQuoteAdapter.quotes(anyList())).thenReturn(quotes("1.00", "-0.35"));
    }

    /**
     * 正式任务跳过缓存重算，固定结果与留存后，重试复用同批次且不再取数
     */
    @Test
    @DisplayName("正式批次强制重算并复用同一结果")
    void formalBatchIsRecomputedFrozenAndReused() {
        EstimateBatchVO ui = estimateService.estimateBatch(new EstimateBatchRequest());
        assertThat(item(ui, KEY_A).getEstimatedChange()).isEqualByComparingTo("1.00");
        when(marketQuoteAdapter.quotes(anyList())).thenReturn(quotes("2.25", "-0.35"));

        EstimateFormalBatchVO first = formalBatchService.prepare(TRADE_DATE);

        assertThat(first.getId()).isNotNull();
        assertThat(first.getReused()).isFalse();
        assertThat(first.getAfterClose()).isFalse();
        assertThat(first.getComputedAt()).isEqualTo(BEFORE_CLOSE);
        assertThat(first.getDataDate()).isEqualTo(TRADE_DATE);
        assertThat(first.getSendStatus()).isEqualTo(SendStatus.PENDING);
        assertThat(first.getAttemptCount()).isZero();
        assertThat(item(first.getEstimate(), KEY_A).getEstimatedChange()).isEqualByComparingTo("2.25");
        List<EstimateSnapshot> rows = snapshotMapper.selectListByQuery(QueryWrapper.create()
                .eq(EstimateSnapshot::getTradeDate, TRADE_DATE));
        assertThat(rows).hasSize(2).allMatch(row -> first.getId().equals(row.getBatchId()));
        assertThat(rows.stream().filter(row -> KEY_A.equals(row.getVarietyKey())).findFirst().orElseThrow()
                .getEstimatedChange()).isEqualByComparingTo("2.25");

        when(marketQuoteAdapter.quotes(anyList())).thenReturn(quotes("3.33", "-0.35"));
        EstimateFormalBatchVO second = formalBatchService.prepare(TRADE_DATE);

        assertThat(second.getReused()).isTrue();
        assertThat(second.getId()).isEqualTo(first.getId());
        assertThat(item(second.getEstimate(), KEY_A).getEstimatedChange()).isEqualByComparingTo("2.25");
        verify(marketQuoteAdapter, times(2)).quotes(anyList());
        assertThat(item(estimateService.estimateBatch(new EstimateBatchRequest()), KEY_A).getEstimatedChange())
                .isEqualByComparingTo("2.25");
    }

    /**
     * 收盘后补跑创建的批次明确标记，不影响收盘前正式批次的含义
     */
    @Test
    @DisplayName("收盘后补算标记到正式批次")
    void afterCloseCatchUpIsMarked() {
        LocalDateTime afterClose = TRADE_DATE.atTime(15, 5);
        when(fundClock.now()).thenReturn(afterClose);

        EstimateFormalBatchVO batch = formalBatchService.prepare(TRADE_DATE);

        assertThat(batch.getAfterClose()).isTrue();
        assertThat(batch.getComputedAt()).isEqualTo(afterClose);
        assertThat(batch.getTradeDate()).isEqualTo(TRADE_DATE);
    }

    /**
     * 晚间校准入账使用正式批次固定下来的逐只结果
     */
    @Test
    @DisplayName("晚间校准读取正式批次留存")
    void calibrationUsesFormalBatchSnapshot() {
        when(marketQuoteAdapter.quotes(anyList())).thenReturn(quotes("2.25", "-0.35"));
        EstimateFormalBatchVO batch = formalBatchService.prepare(TRADE_DATE);
        saveNetWorth("159981", TRADE_DATE, "0.60");
        saveNetWorth("159982", TRADE_DATE, "0.10");
        CalibrationRequest request = new CalibrationRequest();
        request.setTradeDate(TRADE_DATE);
        request.setVarietyKeys(List.of(KEY_A, KEY_B));

        CalibrationResultVO result = calibrationService.calibrate(request);

        assertThat(result.getCalibratedCount()).isEqualTo(2);
        assertThat(result.getGaps()).isEmpty();
        CalibrationItemVO itemA = result.getItems().stream()
                .filter(item -> KEY_A.equals(item.getVarietyKey())).findFirst().orElseThrow();
        assertThat(itemA.getEstimatedChange())
                .isEqualByComparingTo(item(batch.getEstimate(), KEY_A).getEstimatedChange());
        assertThat(itemA.getActualChange()).isEqualByComparingTo("0.60");
        assertThat(result.getItems()).allMatch(item -> "FORMAL_BATCH".equals(item.getEstimateSource())
                && batch.getId().equals(item.getBatchId()) && item.getSnapshotId() != null);
    }

    /**
     * 发送成功记录实际时间与正文，后续失败保留最近一次成功信息并累计尝试次数
     */
    @Test
    @DisplayName("正式批次记录发送状态与成功时间")
    void sendingOutcomeIsRecorded() {
        EstimateFormalBatchVO batch = formalBatchService.prepare(TRADE_DATE);
        LocalDateTime sentAt = BEFORE_CLOSE.plusMinutes(1);
        when(fundClock.now()).thenReturn(sentAt);

        assertThat(formalBatchService.recordOutcome(batch.getId(), SendStatus.SENT, "mail/pre-close.txt")).isTrue();
        EstimateFormalBatch saved = batchMapper.selectOneById(batch.getId());

        assertThat(saved.getSendStatus()).isEqualTo(SendStatus.SENT);
        assertThat(saved.getAttemptCount()).isEqualTo(1);
        assertThat(saved.getSentAt()).isEqualTo(sentAt);
        assertThat(saved.getContentPath()).isEqualTo("mail/pre-close.txt");

        assertThat(formalBatchService.recordOutcome(batch.getId(), SendStatus.FAILED, null)).isTrue();
        EstimateFormalBatch failedAgain = batchMapper.selectOneById(batch.getId());
        assertThat(failedAgain.getSendStatus()).isEqualTo(SendStatus.FAILED);
        assertThat(failedAgain.getAttemptCount()).isEqualTo(2);
        assertThat(failedAgain.getSentAt()).isEqualTo(sentAt);
        assertThat(failedAgain.getContentPath()).isEqualTo("mail/pre-close.txt");
    }

    /**
     * 正式批次固定 A/B/C 后持仓变为 A/C/D，晚间仍以 A/B/C 名单核对且不出现 D 假缺口
     */
    @Test
    @DisplayName("校准按正式批次固定名单而不是晚间持仓")
    void calibrationUsesFormalBatchMembershipAfterHoldingsChange() {
        String keyC = "ETF:159983";
        String keyD = "ETF:159984";
        saveVariety(keyC, "159983", "丙正式批次ETF");
        saveVariety(keyD, "159984", "丁正式批次ETF");
        buy(keyC, "300");
        when(marketQuoteAdapter.quotes(anyList())).thenReturn(Map.of(
                "sz159981", quoteOf("sz159981", "2.25"),
                "sz159982", quoteOf("sz159982", "-0.35"),
                "sz159983", quoteOf("sz159983", "0.80")));
        EstimateFormalBatchVO batch = formalBatchService.prepare(TRADE_DATE);
        assertThat(batch.getEstimate().getRequested()).isEqualTo(3);

        HoldingSellRequest sellB = new HoldingSellRequest();
        sellB.setVarietyKey(KEY_B);
        sellB.setShares(new BigDecimal("500"));
        holdingService.sell(sellB);
        buy(keyD, "200");
        saveNetWorth("159981", TRADE_DATE, "0.60");
        saveNetWorth("159982", TRADE_DATE, "1.00");
        saveNetWorth("159983", TRADE_DATE, "0.20");
        saveNetWorth("159984", TRADE_DATE, "0.10");
        CalibrationRequest request = new CalibrationRequest();
        request.setTradeDate(TRADE_DATE);

        CalibrationResultVO result = calibrationService.calibrate(request);

        assertThat(result.getCalibratedCount()).isEqualTo(3);
        assertThat(result.getGaps()).isEmpty();
        assertThat(result.getItems()).extracting(CalibrationItemVO::getVarietyKey)
                .containsExactlyInAnyOrder(KEY_A, KEY_B, keyC)
                .doesNotContain(keyD);
    }

    /**
     * 正式批次校准只使用同日同批名单内快照，名单外、无批次和错日行记异常且不入误差
     */
    @Test
    @DisplayName("正式批次异常快照排除且不扩大校准名单")
    void anomalousSnapshotsAreExcludedAndReported() {
        EstimateFormalBatchVO batch = formalBatchService.prepare(TRADE_DATE);
        saveNetWorth("159981", TRADE_DATE, "0.60");
        saveNetWorth("159982", TRADE_DATE, "1.00");
        EstimateSnapshot extra = new EstimateSnapshot();
        extra.setVarietyKey("OF:EXTRA");
        extra.setTradeDate(TRADE_DATE);
        extra.setBatchId(batch.getId());
        extra.setCategory("STOCK");
        extra.setBranch("INDEX_ONLY");
        extra.setEvaluable(Boolean.TRUE);
        extra.setQuoteDate(TRADE_DATE);
        snapshotMapper.insertSelective(extra);
        EstimateSnapshot legacy = new EstimateSnapshot();
        legacy.setVarietyKey("OF:LEGACY");
        legacy.setTradeDate(TRADE_DATE);
        legacy.setBatchId(null);
        legacy.setCategory("STOCK");
        legacy.setBranch("INDEX_ONLY");
        legacy.setEvaluable(Boolean.TRUE);
        legacy.setQuoteDate(TRADE_DATE);
        snapshotMapper.insertSelective(legacy);
        EstimateSnapshot wrongDay = new EstimateSnapshot();
        wrongDay.setVarietyKey("OF:WRONGDAY");
        wrongDay.setTradeDate(TRADE_DATE.minusDays(1));
        wrongDay.setBatchId(batch.getId());
        wrongDay.setCategory("STOCK");
        wrongDay.setBranch("INDEX_ONLY");
        wrongDay.setEvaluable(Boolean.TRUE);
        wrongDay.setQuoteDate(TRADE_DATE);
        snapshotMapper.insertSelective(wrongDay);
        CalibrationRequest request = new CalibrationRequest();
        request.setTradeDate(TRADE_DATE);

        CalibrationResultVO result = calibrationService.calibrate(request);

        assertThat(result.getItems()).extracting(CalibrationItemVO::getVarietyKey)
                .containsExactlyInAnyOrder(KEY_A, KEY_B);
        assertThat(result.getGaps()).extracting(com.lilac.domain.vo.CalibrationGapVO::getVarietyKey)
                .contains("OF:EXTRA", "OF:LEGACY", "OF:WRONGDAY");
        assertThat(errorMapper.selectListByQuery(QueryWrapper.create()
                .eq(EstimateError::getVarietyKey, "OF:EXTRA"))).isEmpty();
    }

    /**
     * 应发时刻之前不能手动建正式批次，也不能写快照
     */
    @Test
    @DisplayName("正式时刻前拒绝建批且零写入")
    void earlyPreparationIsRejectedWithoutWrites() {
        when(fundClock.now()).thenReturn(TRADE_DATE.atTime(10, 0));

        assertThatThrownBy(() -> formalBatchService.prepare(TRADE_DATE))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("预览");

        assertThat(batchMapper.selectListByQuery(QueryWrapper.create().where("1 = 1"))).isEmpty();
        assertThat(snapshotMapper.selectListByQuery(QueryWrapper.create().where("1 = 1"))).isEmpty();
    }

    /**
     * 过去日期没有正式批次时不能借用今日行情补造批次
     */
    @Test
    @DisplayName("历史日无正式批次时拒绝补建")
    void historicalPreparationWithoutBatchIsRejected() {
        when(fundClock.now()).thenReturn(TRADE_DATE.plusDays(2).atTime(10, 0));
        when(fundClock.today()).thenReturn(TRADE_DATE.plusDays(2));

        assertThatThrownBy(() -> formalBatchService.prepare(TRADE_DATE))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("过去日期");

        assertThat(batchMapper.selectListByQuery(QueryWrapper.create().where("1 = 1"))).isEmpty();
        assertThat(snapshotMapper.selectListByQuery(QueryWrapper.create().where("1 = 1"))).isEmpty();
    }

    /**
     * 未来日期不能预写正式批次
     */
    @Test
    @DisplayName("未来日期拒绝建批")
    void futurePreparationIsRejected() {
        assertThatThrownBy(() -> formalBatchService.prepare(TRADE_DATE.plusDays(1)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("未来");
        assertThat(batchMapper.selectListByQuery(QueryWrapper.create().where("1 = 1"))).isEmpty();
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
     * 构造两只基金的固定行情
     *
     * @param changeA A 的涨跌幅，百分点
     * @param changeB B 的涨跌幅，百分点
     * @return 带前缀代码到行情的映射
     */
    private Map<String, MarketQuote> quotes(String changeA, String changeB) {
        return Map.of("sz159981", quoteOf("sz159981", changeA), "sz159982", quoteOf("sz159982", changeB));
    }

    /**
     * 构造单只行情
     *
     * @param symbol  带市场前缀的代码
     * @param percent 涨跌幅，百分点
     * @return 行情
     */
    private MarketQuote quoteOf(String symbol, String percent) {
        MarketQuote quote = new MarketQuote();
        quote.setSymbol(MarketSymbol.of(symbol));
        quote.setChangePercent(new BigDecimal(percent));
        quote.setPrice(new BigDecimal("10.00"));
        quote.setPreviousClose(new BigDecimal("9.90"));
        quote.setTradeDate(TRADE_DATE);
        quote.setStatus(QuoteStatus.OK);
        quote.setSource("stub");
        quote.setAdjusted(Boolean.TRUE);
        quote.setRealtime(Boolean.TRUE);
        return quote;
    }

    /**
     * 写入当日实际净值回报
     *
     * @param code   基金代码
     * @param date   净值日期
     * @param equity 当日回报，百分点
     */
    private void saveNetWorth(String code, LocalDate date, String equity) {
        FundNetWorth row = new FundNetWorth();
        row.setFundCode(code);
        row.setNetWorthDate(date);
        row.setUnitNetWorth(new BigDecimal("1.0000"));
        row.setEquityReturn(new BigDecimal(equity));
        netWorthMapper.insertSelective(row);
    }

    /**
     * 按业务主键找一只预估条目
     *
     * @param batch 预估总览
     * @param key   品种业务主键
     * @return 预估条目
     */
    private EstimateVO item(EstimateBatchVO batch, String key) {
        return batch.getItems().stream().filter(item -> key.equals(item.getVarietyKey())).findFirst().orElseThrow();
    }
}
