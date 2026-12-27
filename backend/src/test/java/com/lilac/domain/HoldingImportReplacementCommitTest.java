package com.lilac.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingImportMatch;
import com.lilac.domain.dto.holding.HoldingImportRequest;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.entity.FundNetWorth;
import com.lilac.domain.entity.Holding;
import com.lilac.domain.entity.HoldingChange;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.vo.HoldingImportResultVO;
import com.lilac.engine.EstimateCache;
import com.lilac.enums.HoldingChangeType;
import com.lilac.enums.VarietyType;
import com.lilac.mapper.FundNetWorthMapper;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.HoldingMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.HoldingImportService;
import com.lilac.service.HoldingService;
import com.lilac.service.support.HoldingImportManualPurger;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 账单替换的真实提交回归：中途失败整组回滚且不推进缓存版本，并发导入同一交易号只成功一次
 */
@SpringBootTest
class HoldingImportReplacementCommitTest {

    private static final String ROLLBACK_FROM = "OF:999881";
    private static final String ROLLBACK_TO = "OF:999882";
    private static final String COMMIT_KEY = "OF:999883";
    private static final String CONCURRENT_KEY = "OF:999884";
    private static final List<String> KEYS = List.of(ROLLBACK_FROM, ROLLBACK_TO, COMMIT_KEY, CONCURRENT_KEY);
    private static final List<String> CODES = List.of("999881", "999882", "999883", "999884");

    @Autowired
    private HoldingImportService holdingImportService;

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private VarietyMapper varietyMapper;

    @Autowired
    private HoldingMapper holdingMapper;

    @Autowired
    private HoldingChangeMapper holdingChangeMapper;

    @Autowired
    private HoldingImportManualPurger manualPurger;

    @Autowired
    private FundNetWorthMapper fundNetWorthMapper;

    @Autowired
    private EstimateCache estimateCache;

    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 清理专用测试品种并准备基础数据与净值
     */
    @BeforeEach
    void setUp() {
        clean();
        ensureVariety(ROLLBACK_FROM, "999881", true);
        ensureVariety(ROLLBACK_TO, "999882", false);
        ensureVariety(COMMIT_KEY, "999883", true);
        ensureVariety(CONCURRENT_KEY, "999884", true);
        for (String code : CODES) {
            FundNetWorth point = new FundNetWorth();
            point.setFundCode(code);
            point.setNetWorthDate(LocalDate.of(2026, 2, 20));
            point.setUnitNetWorth(BigDecimal.ONE);
            fundNetWorthMapper.insertSelective(point);
        }
    }

    /**
     * 清理专用测试品种留下的数据
     */
    @AfterEach
    void tearDown() {
        clean();
    }

    /**
     * 替换已写入新流水后同组另一品种入账失败：整组回滚，原流水、批次、持仓与缓存版本不变
     */
    @Test
    @DisplayName("组内后续行失败时整组回滚且不推进缓存版本")
    void laterRowFailureRollsBackReplacement() {
        LocalDate buyDate = LocalDate.of(2026, 3, 1);
        manualBuy(ROLLBACK_FROM, "100", "1", buyDate);
        HoldingChange manual = onlyBuyChange(ROLLBACK_FROM);
        Long manualId = manual.getId();
        Long originalHoldingId = manual.getHoldingId();
        String versionBefore = estimateCache.currentVersion();
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(
                buyRow(1, ROLLBACK_FROM, "RB-BILL", "100", "1", buyDate),
                convertOutRow(2, ROLLBACK_FROM, "RB-CONV", "1", LocalDate.of(2026, 4, 1)),
                convertInRow(3, ROLLBACK_TO, "RB-CONV#IN", "1", LocalDate.of(2026, 4, 2))));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeIds(List.of(manualId));
        request.setReplaceChangeRevisions(Map.of(manualId.toString(), manualPurger.revisionOf(manual)));

        HoldingImportResultVO result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isZero();
        assertThat(result.getRows()).hasSize(3).allMatch(row -> Boolean.FALSE.equals(row.getSuccess()));
        assertThat(result.getRows().get(0).getMessage()).contains("类型待确认");
        assertThat(estimateCache.currentVersion()).isEqualTo(versionBefore);
        assertThat(holdingChangeMapper.selectOneById(manualId)).isNotNull();
        assertThat(holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, ROLLBACK_FROM))).hasSize(1);
        assertThat(holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, ROLLBACK_TO))).isEmpty();
        Holding batch = holdingMapper.selectOneById(originalHoldingId);
        assertThat(batch).isNotNull();
        assertThat(batch.getShares()).isEqualByComparingTo("100");
        assertThat(holdingService.summaryOf(ROLLBACK_FROM).getTotalShares()).isEqualByComparingTo("100");
        assertThat(holdingService.summaryOf(ROLLBACK_TO).getHolding()).isFalse();
    }

    /**
     * 替换成功提交后才推进缓存版本，并沿用原持仓批次主键
     */
    @Test
    @DisplayName("替换成功提交后推进缓存版本并沿用原批次")
    void successfulReplacementAdvancesCacheVersion() {
        LocalDate date = LocalDate.of(2026, 3, 2);
        manualBuy(COMMIT_KEY, "100", "1", date);
        HoldingChange manual = onlyBuyChange(COMMIT_KEY);
        Long originalHoldingId = manual.getHoldingId();
        String versionBefore = estimateCache.currentVersion();
        HoldingImportMatch match = new HoldingImportMatch();
        match.setChangeId(String.valueOf(manual.getId()));
        match.setRevision(manualPurger.revisionOf(manual));
        match.setTradeNos(List.of("COMMIT-1"));
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buyRow(1, COMMIT_KEY, "COMMIT-1", "100", "1", date)));
        request.setReplaceManual(Boolean.TRUE);
        request.setReplaceChangeMatches(List.of(match));

        HoldingImportResultVO result = holdingImportService.importBatch(request);

        assertThat(result.getImportedCount()).isEqualTo(1);
        assertThat(estimateCache.currentVersion()).isNotEqualTo(versionBefore);
        assertThat(holdingChangeMapper.selectOneById(manual.getId())).isNull();
        HoldingChange bill = holdingChangeMapper.selectOneByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, COMMIT_KEY).eq(HoldingChange::getTradeNo, "COMMIT-1"));
        assertThat(bill).isNotNull();
        assertThat(bill.getHoldingId()).isEqualTo(originalHoldingId);
        assertThat(holdingMapper.selectOneById(originalHoldingId).getShares()).isEqualByComparingTo("100");
        assertThat(holdingService.summaryOf(COMMIT_KEY).getTotalShares()).isEqualByComparingTo("100");
    }

    /**
     * 超过 JS 安全整数范围的雪花 ID 在替换映射与回执里都按字符串完整往返
     */
    @Test
    @DisplayName("雪花 ID 在替换映射与回执里按字符串往返")
    void replaceMatchesKeepSnowflakeIdAsString() throws Exception {
        String changeId = "9007199254740993123";
        String newChangeId = "9007199254740993124";
        HoldingImportMatch match = new HoldingImportMatch();
        match.setChangeId(changeId);
        match.setRevision("rev-1");
        match.setTradeNos(List.of("T-1"));
        HoldingImportRequest request = new HoldingImportRequest();
        request.setReplaceChangeMatches(List.of(match));

        String requestJson = objectMapper.writeValueAsString(request);
        assertThat(requestJson).contains("\"changeId\":\"" + changeId + "\"");
        HoldingImportRequest parsed = objectMapper.readValue(requestJson, HoldingImportRequest.class);
        assertThat(parsed.getReplaceChangeMatches()).hasSize(1);
        assertThat(parsed.getReplaceChangeMatches().get(0).getChangeId()).isEqualTo(changeId);

        HoldingImportResultVO vo = new HoldingImportResultVO();
        HoldingImportResultVO.Row row = new HoldingImportResultVO.Row();
        row.setSeq(1);
        row.setSuccess(Boolean.TRUE);
        row.setChangeId(newChangeId);
        row.setHoldingId("9007199254740993125");
        row.setReplacedChangeIds(List.of(changeId));
        vo.setRows(List.of(row));
        String responseJson = objectMapper.writeValueAsString(vo);
        assertThat(responseJson).contains("\"changeId\":\"" + newChangeId + "\"");
        assertThat(responseJson).contains("\"holdingId\":\"9007199254740993125\"");
        assertThat(responseJson).contains("\"replacedChangeIds\":[\"" + changeId + "\"]");
    }

    /**
     * 并发场景下同一交易号只成功一次
     */
    @Test
    @DisplayName("并发导入同一交易号最多一次成功入账")
    void concurrentImportSameTradeNoSucceedsOnce() throws Exception {
        LocalDate date = LocalDate.of(2026, 3, 3);
        manualBuy(CONCURRENT_KEY, "100", "1", date);
        HoldingChange manual = onlyBuyChange(CONCURRENT_KEY);
        String revision = manualPurger.revisionOf(manual);
        String versionBefore = estimateCache.currentVersion();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<String> task = () -> {
            HoldingImportMatch match = new HoldingImportMatch();
            match.setChangeId(String.valueOf(manual.getId()));
            match.setRevision(revision);
            match.setTradeNos(List.of("CONC-1"));
            HoldingImportRequest request = new HoldingImportRequest();
            request.setRows(List.of(buyRow(1, CONCURRENT_KEY, "CONC-1", "100", "1", date)));
            request.setReplaceManual(Boolean.TRUE);
            request.setReplaceChangeMatches(List.of(match));
            start.await();
            try {
                HoldingImportResultVO vo = holdingImportService.importBatch(request);
                return vo.getImportedCount() == 1 ? "SUCCESS" : "FAILED:" + vo.getRows().get(0).getMessage();
            } catch (RuntimeException e) {
                return "FAILED:" + e.getMessage();
            }
        };
        Future<String> first = pool.submit(task);
        Future<String> second = pool.submit(task);
        start.countDown();
        String one = first.get(30, TimeUnit.SECONDS);
        String two = second.get(30, TimeUnit.SECONDS);
        pool.shutdownNow();
        assertThat(List.of(one, two).stream().filter("SUCCESS"::equals).count()).isEqualTo(1);
        String failed = one.startsWith("FAILED") ? one : two;
        assertThat(failed).contains("重新预览");
        assertThat(estimateCache.currentVersion()).isNotEqualTo(versionBefore);
        List<HoldingChange> rows = holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                .eq(HoldingChange::getVarietyKey, CONCURRENT_KEY));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getTradeNo()).isEqualTo("CONC-1");
        assertThat(rows.get(0).getHoldingId()).isNotNull();
        assertThat(holdingService.summaryOf(CONCURRENT_KEY).getTotalShares()).isEqualByComparingTo("100");
        assertThat(holdingChangeMapper.selectOneById(manual.getId())).isNull();
    }

    /**
     * 清理专用测试品种的持仓、流水、品种与净值
     */
    private void clean() {
        for (String key : KEYS) {
            holdingChangeMapper.deleteByQuery(QueryWrapper.create().eq(HoldingChange::getVarietyKey, key));
            holdingMapper.deleteByQuery(QueryWrapper.create().eq(Holding::getVarietyKey, key));
            varietyMapper.deleteByQuery(QueryWrapper.create().eq(Variety::getVarietyKey, key));
        }
        for (String code : CODES) {
            fundNetWorthMapper.deleteByQuery(QueryWrapper.create().eq(FundNetWorth::getFundCode, code));
        }
    }

    /**
     * 保证测试品种存在
     *
     * @param key       业务主键
     * @param code      6 位代码
     * @param confirmed 是否已确认类型
     */
    private void ensureVariety(String key, String code, boolean confirmed) {
        Variety variety = new Variety();
        variety.setVarietyKey(key);
        variety.setVarietyCode(code);
        variety.setVarietyName("替换提交测试 " + code);
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(confirmed);
        varietyMapper.insertSelective(variety);
    }

    /**
     * 录一笔手工买入
     *
     * @param key    品种主键
     * @param shares 份额
     * @param cost   成本价
     * @param date   建仓日
     */
    private void manualBuy(String key, String shares, String cost, LocalDate date) {
        HoldingBuyRequest request = new HoldingBuyRequest();
        request.setVarietyKey(key);
        request.setShares(new BigDecimal(shares));
        request.setCostPrice(new BigDecimal(cost));
        request.setOpenDate(date);
        holdingService.buy(request);
    }

    /**
     * 取品种下唯一的手工买入流水
     *
     * @param key 品种主键
     * @return 手工买入流水
     */
    private HoldingChange onlyBuyChange(String key) {
        return holdingChangeMapper.selectListByQuery(QueryWrapper.create()
                        .eq(HoldingChange::getVarietyKey, key)
                        .eq(HoldingChange::getChangeType, HoldingChangeType.BUY))
                .stream().filter(row -> row.getTradeNo() == null || row.getTradeNo().isBlank())
                .findFirst().orElseThrow();
    }

    /**
     * 造一条买入导入行
     *
     * @param seq     行内序号
     * @param key     品种主键
     * @param tradeNo 交易号
     * @param shares  份额
     * @param cost    净值
     * @param date    成交日
     * @return 导入行
     */
    private HoldingImportRow buyRow(int seq, String key, String tradeNo, String shares, String cost,
                                    LocalDate date) {
        HoldingImportRow row = new HoldingImportRow();
        row.setSeq(seq);
        row.setVarietyKey(key);
        row.setAction("BUY");
        row.setShares(new BigDecimal(shares));
        row.setUnitPrice(new BigDecimal(cost));
        row.setTradeDate(date);
        row.setTradeNo(tradeNo);
        return row;
    }

    /**
     * 造一条转换转出行
     *
     * @param seq     行内序号
     * @param key     品种主键
     * @param tradeNo 交易号
     * @param shares  转出份额
     * @param date    转出日
     * @return 导入行
     */
    private HoldingImportRow convertOutRow(int seq, String key, String tradeNo, String shares, LocalDate date) {
        HoldingImportRow row = new HoldingImportRow();
        row.setSeq(seq);
        row.setVarietyKey(key);
        row.setAction("CONVERT");
        row.setShares(new BigDecimal(shares));
        row.setUnitPrice(BigDecimal.ONE);
        row.setTradeDate(date);
        row.setTradeNo(tradeNo);
        return row;
    }

    /**
     * 造一条转换转入行
     *
     * @param seq     行内序号
     * @param key     品种主键
     * @param tradeNo 交易号
     * @param shares  转入份额
     * @param date    转入日
     * @return 导入行
     */
    private HoldingImportRow convertInRow(int seq, String key, String tradeNo, String shares, LocalDate date) {
        HoldingImportRow row = new HoldingImportRow();
        row.setSeq(seq);
        row.setVarietyKey(key);
        row.setAction("CONVERT_IN");
        row.setShares(new BigDecimal(shares));
        row.setUnitPrice(BigDecimal.ONE);
        row.setTradeDate(date);
        row.setTradeNo(tradeNo);
        return row;
    }
}
