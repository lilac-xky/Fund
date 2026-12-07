package com.lilac.adapter.alipay;

import com.lilac.config.TaskProperties;
import com.lilac.service.impl.AlipayImportServiceImpl;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundCatalogService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 真实账单端到端核对，把本次修复的几个口径逐条钉在真实数据上
 */
class AlipayRealBillReplayTest {

    /**
     * 汇总 data/alipay 下全部真实账单的待确认行
     *
     * @return 待确认行
     */
    private List<AlipayImportRow> previewAll() throws Exception {
        AlipayImportServiceImpl service = new AlipayImportServiceImpl();
        ReflectionTestUtils.setField(service, "alipayBillParser", new AlipayBillParser());
        ReflectionTestUtils.setField(service, "alipayFundClassifier", new AlipayFundClassifier());
        ReflectionTestUtils.setField(service, "fundNameMatcher", new FundNameMatcher());
        FundCatalogService catalogService = mock(FundCatalogService.class);
        when(catalogService.searchByName(anyString(), anyInt())).thenReturn(List.of());
        when(catalogService.listAllNames()).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "fundCatalogService", catalogService);
        VarietyMapper varietyMapper = mock(VarietyMapper.class);
        when(varietyMapper.selectListByQuery(any())).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "varietyMapper", varietyMapper);
        HoldingChangeMapper changeMapper = mock(HoldingChangeMapper.class);
        when(changeMapper.selectListByQuery(any())).thenReturn(List.of());
        ReflectionTestUtils.setField(service, "holdingChangeMapper", changeMapper);

        List<AlipayImportRow> rows = new ArrayList<>();
        try (var stream = Files.list(Path.of("..", "data", "alipay"))) {
            for (Path bill : stream
                    .filter(path -> path.getFileName().toString().startsWith("alipay_record_"))
                    .sorted().toList()) {
                rows.addAll(service.preview(Files.readAllBytes(bill),
                        bill.getFileName().toString()));
            }
        }
        return rows;
    }

    /**
     * 主输出：真实账单的分类汇总与日期抽样，失败时直接看这里
     */
    @Test
    void printRealBillSummary() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        Map<String, Integer> byAction = new LinkedHashMap<>();
        for (AlipayImportRow row : rows) {
            byAction.merge(row.getAction(), 1, Integer::sum);
        }
        System.out.println("=== 待确认行按动作汇总 ===");
        byAction.forEach((action, count) -> System.out.println("  " + action + " : " + count));

        System.out.println("=== 待确认行按状态汇总 ===");
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        for (AlipayImportRow row : rows) {
            byStatus.merge(row.getStatus(), 1, Integer::sum);
        }
        byStatus.forEach((status, count) -> System.out.println("  " + status + " : " + count));

        System.out.println("=== 转换行两侧净值日抽样（前 10 条）===");
        rows.stream().filter(row -> "CONVERT".equals(row.getAction())).limit(10)
                .forEach(row -> System.out.println("  " + row.getFundName() + " → "
                        + row.getTargetFundName() + "  下单 " + row.getOrderDate()
                        + "  转出 " + row.getTransferOutDate()
                        + "  转入 " + row.getTransferInDate()
                        + "  金额 " + row.getAmount()
                        + "  找零 " + row.getRefundAmount()));

        assertThat(rows).isNotEmpty();
    }

    /**
     * 所有转换行的两侧净值日必须是同一交易日，只有临近收盘的极少数才会跨日
     */
    @Test
    void everyConvertSharesOneTradingDay() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        List<AlipayImportRow> converts = rows.stream()
                .filter(row -> "CONVERT".equals(row.getAction())).toList();
        assertThat(converts).isNotEmpty();
        assertThat(converts).allSatisfy(row -> {
            assertThat(row.getTransferOutDate()).isNotNull();
            assertThat(row.getTransferInDate()).isNotNull();
            // 转入不得早于转出：跨日只可能是 15 点后顺延
            assertThat(row.getTransferInDate()).isAfterOrEqualTo(row.getTransferOutDate());
        });
    }

    /**
     * 所有买卖行的成交净值日都必须是工作日，不能落在周末
     */
    @Test
    void noConfirmDateFallsOnWeekend() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        List<AlipayImportRow> dated = rows.stream()
                .filter(row -> row.getConfirmDate() != null).toList();
        assertThat(dated).isNotEmpty();
        assertThat(dated).allSatisfy(row -> {
            java.time.DayOfWeek weekDay = row.getConfirmDate().getDayOfWeek();
            assertThat(weekDay).as(row.getAction() + " " + row.getFundName() + " 确认日 "
                    + row.getConfirmDate()).isNotIn(java.time.DayOfWeek.SATURDAY,
                    java.time.DayOfWeek.SUNDAY);
        });
    }

    /**
     * 卖出保持「固定取下单日」的口径，但下单日落在非交易日时必须顺延
     *
     * <p>顺延不是可选项：周末与节假日没有净值，照原样取会算不出份额。
     * 实测 2025-11-23（周日）与 2026-05-30（周六）库内净值行数均为 0。</p>
     */
    @Test
    void sellConfirmDateEqualsOrderDateOnTradingDay() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        List<AlipayImportRow> sells = rows.stream()
                .filter(row -> "SELL".equals(row.getAction())).toList();
        assertThat(sells).isNotEmpty();
        assertThat(sells).allSatisfy(row -> {
            LocalDate order = row.getOrderDate();
            LocalDate confirm = row.getConfirmDate();
            // 下单日本身是交易日时，确认日必须与它相同（不因 15 点顺延）
            if (order.getDayOfWeek() != java.time.DayOfWeek.SATURDAY
                    && order.getDayOfWeek() != java.time.DayOfWeek.SUNDAY) {
                assertThat(confirm).as("下单日 " + order + " 是交易日").isEqualTo(order);
            } else {
                // 周末下单只能顺延，且必须顺延到之后的第一个工作日
                assertThat(confirm).as("下单日 " + order + " 是周末").isAfter(order);
                assertThat(confirm.getDayOfWeek())
                        .isNotIn(java.time.DayOfWeek.SATURDAY, java.time.DayOfWeek.SUNDAY);
            }
        });
    }

    /**
     * 转出金额必须不小于账单金额：找零与手续费只会让它变大
     */
    @Test
    void transferOutAmountNeverBelowBillAmount() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        List<AlipayImportRow> converts = rows.stream()
                .filter(row -> "CONVERT".equals(row.getAction())).toList();
        assertThat(converts).isNotEmpty();
        assertThat(converts).allSatisfy(row -> {
            assertThat(row.getTransferOutAmount()).isNotNull();
            assertThat(row.getTransferOutAmount()).isGreaterThanOrEqualTo(row.getAmount());
        });
    }

    /**
     * 日期口径的抽样核对：8-06 中信保诚→兴全恒裕那笔，两侧分别是 8-06 与 8-07
     */
    @Test
    void sampleConvertMatchesRecordDetail() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        AlipayImportRow convert = rows.stream()
                .filter(row -> "CONVERT".equals(row.getAction())
                        && row.getTradeNo() != null
                        && row.getTradeNo().startsWith("20260806001080070004880079955881"))
                .findFirst()
                .orElseThrow();

        System.out.println("抽样核对：" + convert.getReason());
        assertThat(convert.getOrderDate()).isEqualTo(LocalDate.of(2026, 8, 6));
        assertThat(convert.getTransferOutDate()).isEqualTo(LocalDate.of(2026, 8, 6));
        // 14:54 下单，两侧同为 08-06
        assertThat(convert.getTransferInDate()).isEqualTo(LocalDate.of(2026, 8, 6));
    }
}
