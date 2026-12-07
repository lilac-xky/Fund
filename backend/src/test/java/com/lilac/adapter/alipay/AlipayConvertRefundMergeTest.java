package com.lilac.adapter.alipay;

import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundCatalogService;
import com.lilac.service.impl.AlipayImportServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 转换找零与手续费的回归：转出金额必须同时含找零与赎回费
 */
class AlipayConvertRefundMergeTest {

    private AlipayImportServiceImpl service;

    /**
     * 装配服务，全集与品种表用桩
     */
    @BeforeEach
    void setUp() {
        service = new AlipayImportServiceImpl();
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
    }

    /**
     * 汇总全部真实账单的待确认行
     *
     * @return 待确认行
     */
    private List<AlipayImportRow> previewAll() throws Exception {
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
     * 账单里转换行的金额已是扣完差异的净额，退款行按组抵消后转换保留原额
     */
    @Test
    @DisplayName("转换保留账单净额，退款行不出现")
    void convertKeepsBillNetAmount() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        // 8-10 华商→金信民兴：账单金额 18.80 已是净额，不得再减 0.84
        AlipayImportRow convert = rows.stream()
                .filter(row -> "CONVERT".equals(row.getAction())
                        && "华商均衡成长混合C".equals(row.getFundName())
                        && row.getTradeNo() != null && row.getTradeNo().startsWith("20260810"))
                .findFirst()
                .orElseThrow();
        assertThat(convert.getAmount()).isEqualByComparingTo("18.80");

        // 转入侧与转出侧金额一致
        AlipayImportRow in = rows.stream()
                .filter(row -> "CONVERT_IN".equals(row.getAction())
                        && "金信民兴债券C".equals(row.getFundName())
                        && row.getTradeNo() != null
                        && row.getTradeNo().startsWith("20260810"))
                .findFirst()
                .orElseThrow();
        assertThat(in.getAmount()).isEqualByComparingTo("18.80");

        // 退款行（含转换找零退款）不再单独出现
        assertThat(rows).noneMatch(row -> "REFUND".equals(row.getAction()));
    }

    /**
     * 转出金额 = 账单金额 + 找零，二者都体现在 transferOutAmount 上
     */
    @Test
    @DisplayName("转出金额含找零")
    void transferOutAmountIncludesRefund() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        AlipayImportRow convert = rows.stream()
                .filter(row -> "CONVERT".equals(row.getAction())
                        && "华商均衡成长混合C".equals(row.getFundName())
                        && row.getTradeNo() != null && row.getTradeNo().startsWith("20260810"))
                .findFirst()
                .orElseThrow();

        assertThat(convert.getRefundAmount()).isEqualByComparingTo("0.84");
        assertThat(convert.getTransferOutAmount()).isEqualByComparingTo("19.64");
        // 说明里必须写清楚找零与手续费口径，缺手续费时要提示去核对
        assertThat(convert.getReason()).contains("找零");
        assertThat(convert.getReason()).contains("手续费");
    }

    /**
     * 转换说明里必须同时给出转出与转入两个净值日
     */
    @Test
    @DisplayName("转换说明给出两侧净值日")
    void convertReasonShowsBothDates() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        AlipayImportRow convert = rows.stream()
                .filter(row -> "CONVERT".equals(row.getAction())
                        && row.getTradeNo() != null
                        && row.getTradeNo().startsWith("20260806001080070004880079955881"))
                .findFirst()
                .orElseThrow();

        assertThat(convert.getReason()).contains("转出净值日");
        assertThat(convert.getReason()).contains("转入净值日");
        assertThat(convert.getTransferOutDate()).isEqualTo(java.time.LocalDate.of(2026, 8, 6));
        assertThat(convert.getTransferInDate()).isEqualTo(java.time.LocalDate.of(2026, 8, 7));
    }
}
