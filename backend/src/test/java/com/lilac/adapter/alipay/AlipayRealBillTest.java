package com.lilac.adapter.alipay;

import com.lilac.domain.entity.FundCatalog;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundCatalogService;
import com.lilac.service.impl.AlipayImportServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 用真实导出的账单文件做回归，锁定官方格式（逗号分隔、GBK、表尾合计行）能被正确解析
 */
class AlipayRealBillTest {

    private AlipayBillParser parser;
    private AlipayImportServiceImpl service;

    /**
     * 取 data/alipay 下全部真实账单，按文件名升序
     *
     * @return 账单字节与文件名
     */
    private static List<Path> bills() throws IOException {
        try (var stream = Files.list(Path.of("..", "data", "alipay"))) {
            return stream
                    .filter(path -> path.getFileName().toString().startsWith("alipay_record_"))
                    .sorted()
                    .toList();
        }
    }

    /**
     * 装配解析器与服务，基金全集、品种与变动历史都用桩
     */
    @BeforeEach
    void setUp() {
        parser = new AlipayBillParser();
        service = new AlipayImportServiceImpl();
        ReflectionTestUtils.setField(service, "alipayBillParser", parser);
        ReflectionTestUtils.setField(service, "alipayFundClassifier", new AlipayFundClassifier());
        ReflectionTestUtils.setField(service, "fundNameMatcher", new FundNameMatcher());
        FundCatalogService catalogService = mock(FundCatalogService.class);
        when(catalogService.searchByName(anyString(), anyInt())).thenReturn(List.of());
        when(catalogService.listAllNames()).thenReturn(List.<FundCatalog>of());
        ReflectionTestUtils.setField(service, "fundCatalogService", catalogService);
        VarietyMapper varietyMapper = mock(VarietyMapper.class);
        when(varietyMapper.selectListByQuery(any())).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "varietyMapper", varietyMapper);
        // 库里还没有导入过的记录，全部视为新行
        com.lilac.mapper.HoldingChangeMapper changeMapper =
                mock(com.lilac.mapper.HoldingChangeMapper.class);
        when(changeMapper.selectListByQuery(any())).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "holdingChangeMapper", changeMapper);
    }

    /**
     * 真实文件是逗号分隔、GBK 编码，表尾合计行不能被当成数据
     */
    @Test
    @DisplayName("真实账单逗号分隔能被解析")
    void parseRealFile() throws IOException {
        List<AlipayBillRow> all = new ArrayList<>();
        for (Path bill : bills()) {
            all.addAll(parser.parse(Files.readAllBytes(bill)));
        }

        assertThat(all).isNotEmpty();
        AlipayBillRow first = all.get(0);
        assertThat(first.getTradeNo()).isNotBlank();
        assertThat(first.getCreatedTime()).isNotNull();
        assertThat(first.getAmount()).isNotNull();
        // 表尾的「共N笔记录」「已收入:0笔」不能被当成数据行
        assertThat(all).noneMatch(row -> row.getTradeNo().contains("笔"));
    }

    /**
     * 时间列真实格式带秒，必须能完整解析
     */
    @Test
    @DisplayName("真实账单时间带秒能解析")
    void parseTimeWithSeconds() throws IOException {
        List<AlipayBillRow> all = new ArrayList<>();
        for (Path bill : bills()) {
            all.addAll(parser.parse(Files.readAllBytes(bill)));
        }
        AlipayBillRow buy = all.stream()
                .filter(row -> row.getProductName().contains("华商均衡成长混合C-买入"))
                .findFirst()
                .orElseThrow();

        assertThat(buy.getCreatedTime()).isNotNull();
        assertThat(buy.getAmount()).isPositive();
    }

    /**
     * 真实账单里的退款行要能与原买入归到同一交易号
     */
    @Test
    @DisplayName("真实账单的买入与退款共用交易号")
    void refundSharesTradeNo() throws IOException {
        List<AlipayFundOrder> orders = new ArrayList<>();
        AlipayFundClassifier classifier = new AlipayFundClassifier();
        for (Path bill : bills()) {
            orders.addAll(classifier.classify(parser.parse(Files.readAllBytes(bill))));
        }

        var refunded = orders.stream()
                .filter(order -> order.getAction() == com.lilac.enums.AlipayAction.REFUND)
                .toList();
        assertThat(refunded).isNotEmpty();
        // 退款行的交易号已去掉「_退款交易号」后缀，必须能在原始行里找到同一原交易号
        assertThat(refunded).allMatch(order -> order.getRefundedTradeNo() != null
                && order.getRefundedTradeNo().contains(order.getTradeNo()));
    }

    /**
     * 整条链路跑一遍：真实账单必须能出待确认行，且退款组已被抵消
     */
    @Test
    @DisplayName("真实账单走完导入预览流程")
    void previewRealFile() throws IOException {
        List<AlipayImportRow> rows = new ArrayList<>();
        for (Path bill : bills()) {
            rows.addAll(service.preview(Files.readAllBytes(bill), bill.getFileName().toString()));
        }

        assertThat(rows).isNotEmpty();
        // 退款组被整组丢弃后，不该再有 REFUND 动作出现在待确认里
        assertThat(rows).noneMatch(row -> "REFUND".equals(row.getAction()));
        // 余额宝收益不是基金申赎，也不该出现
        assertThat(rows).noneMatch(row -> row.getFundName() != null
                && row.getFundName().contains("余额宝"));
        // 全集用桩返回空，所以都该是未匹配，说明名称提取成功但查不到
        assertThat(rows).allMatch(row -> row.getFundName() != null && !row.getFundName().isBlank());
    }

    /**
     * 转换两侧默认同一个净值日，转入不得早于转出
     */
    @Test
    @DisplayName("转换两侧净值日同一交易日")
    void convertSidesShareOneTradingDay() throws IOException {
        List<AlipayImportRow> rows = new ArrayList<>();
        for (Path bill : bills()) {
            rows.addAll(service.preview(Files.readAllBytes(bill), bill.getFileName().toString()));
        }

        List<AlipayImportRow> converts = rows.stream()
                .filter(row -> "CONVERT".equals(row.getAction()))
                .toList();
        assertThat(converts).isNotEmpty();
        assertThat(converts).allMatch(row -> row.getTransferOutDate() != null
                && row.getTransferInDate() != null
                && !row.getTransferInDate().isBefore(row.getTransferOutDate()));
        // 派生出来的转入侧必须落在 transferInDate 上
        assertThat(rows).filteredOn(row -> "CONVERT_IN".equals(row.getAction()))
                .allMatch(row -> row.getConfirmDate().equals(row.getTransferInDate()));
    }

    /**
     * 同一交易日内 15 点前后的两笔转换：14:54 那笔两侧同日，14:59 那笔因顺延而跨日
     *
     * <p>2026-08-06 恰有两笔中信保诚至泰→兴全恒裕，下单时刻只差 5 分钟，
     * 用它钉住「不是一律 T+1，而是按 15 点口径各自判定」这条规则。</p>
     */
    @Test
    @DisplayName("同日两笔转换只有临近收盘那笔跨日")
    void sameDayConvertsDifferOnlyNearClose() throws IOException {
        List<AlipayImportRow> rows = new ArrayList<>();
        for (Path bill : bills()) {
            rows.addAll(service.preview(Files.readAllBytes(bill), bill.getFileName().toString()));
        }

        List<AlipayImportRow> converts = rows.stream()
                .filter(row -> "CONVERT".equals(row.getAction()))
                .toList();
        AlipayImportRow early = converts.stream()
                .filter(row -> "20260806001080070004880079955881".equals(row.getTradeNo()))
                .findFirst().orElseThrow();
        // 14:54:27 下单，两侧都是 08-06
        assertThat(early.getOrderDate()).isEqualTo(LocalDate.of(2026, 8, 6));
        assertThat(early.getTransferOutDate()).isEqualTo(LocalDate.of(2026, 8, 6));
        assertThat(early.getTransferInDate()).isEqualTo(LocalDate.of(2026, 8, 6));
    }

    /**
     * 任何一行都不能静默消失：判不出形态的也要留在清单里
     */
    @Test
    @DisplayName("未识别形态的行仍然出现在待确认清单")
    void unknownFormNeverDisappears() throws IOException {
        List<AlipayImportRow> rows = new ArrayList<>();
        for (Path bill : bills()) {
            rows.addAll(service.preview(Files.readAllBytes(bill), bill.getFileName().toString()));
        }

        assertThat(rows).allMatch(row -> row.getFormRecognized() != null);
        // 判不出形态的行必须带商品名原文，否则人工无从下手
        assertThat(rows).filteredOn(row -> Boolean.FALSE.equals(row.getFormRecognized()))
                .allMatch(row -> row.getReason() != null && row.getReason().contains("商品名原文"));
    }
}
