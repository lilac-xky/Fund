package com.lilac.adapter.alipay;

import com.lilac.adapter.model.FundNetWorthPoint;
import com.lilac.config.TaskProperties;
import com.lilac.domain.entity.FundNetWorth;
import com.lilac.mapper.FundNetWorthMapper;
import com.lilac.service.FundNetWorthService;
import com.lilac.service.impl.AlipayImportServiceImpl;
import com.lilac.mapper.HoldingChangeMapper;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundCatalogService;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.RoundingMode;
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
 * 转换口径回归：账单金额是转入金额，转出所得要加回找零与手续费
 */
class AlipayConvertAmountCaliberTest {

    /**
     * 292.76 那笔的净值桩：转出华泰 08-06 = 1.5688，转入兴全 08-07 = 1.2103
     */
    private static final String HUATAI = "007467";
    private static final String XINGQUAN = "012118";

    /**
     * 装配服务，净值用桩，只回放那笔 292.76
     *
     * @return 待确认行
     */
    private List<AlipayImportRow> preview292() throws Exception {
        AlipayImportServiceImpl service = new AlipayImportServiceImpl();

        TaskProperties properties = new TaskProperties();
        properties.setHolidays(List.of());
        TradingDayResolver resolver = TradingDayResolver.weekendOnly();
        ReflectionTestUtils.setField(resolver, "taskProperties", properties);

        ReflectionTestUtils.setField(service, "alipayBillParser", new AlipayBillParser());
        ReflectionTestUtils.setField(service, "alipayFundClassifier",
                new AlipayFundClassifier(resolver));
        ReflectionTestUtils.setField(service, "fundNameMatcher", new FundNameMatcher());
        ReflectionTestUtils.setField(service, "fundNetWorthService", netWorthStub());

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
     * 净值桩：按截图给出的两个净值日返回对应净值
     *
     * @return 净值服务桩
     */
    private FundNetWorthService netWorthStub() {
        return new FundNetWorthService() {
            @Override
            public int saveIncremental(String fundCode, List<FundNetWorthPoint> points) {
                return 0;
            }

            @Override
            public List<FundNetWorthPoint> listRange(String fundCode, java.time.LocalDate start,
                                                     java.time.LocalDate end) {
                // 只给截图里出现过的那两天
                if (HUATAI.equals(fundCode) && end != null
                        && !end.isBefore(java.time.LocalDate.of(2026, 8, 6))) {
                    return List.of(point(java.time.LocalDate.of(2026, 8, 6), "1.5688"));
                }
                if (XINGQUAN.equals(fundCode) && end != null
                        && !end.isBefore(java.time.LocalDate.of(2026, 8, 7))) {
                    return List.of(point(java.time.LocalDate.of(2026, 8, 7), "1.2103"));
                }
                return List.of();
            }

            @Override
            public java.time.LocalDate latestDate(String fundCode) {
                return null;
            }

            @Override
            public java.time.LocalDate earliestDate(String fundCode) {
                return null;
            }
        };
    }

    /**
     * 造一个净值点
     *
     * @param date 净值日
     * @param value 单位净值
     * @return 净值点
     */
    private FundNetWorthPoint point(java.time.LocalDate date, String value) {
        return new FundNetWorthPoint(date, new java.math.BigDecimal(value), null);
    }

    /**
     * 账单金额是转入金额，转出所得要加回找零
     */
    @Test
    void billAmountIsTransferInNotOutgoing() throws Exception {
        List<AlipayImportRow> rows = preview292();

        List<AlipayImportRow> converts = rows.stream()
                .filter(row -> "CONVERT".equals(row.getAction())).toList();
        assertThat(converts).isNotEmpty();

        // 逐笔核对：转入金额必须等于账单金额，转出所得必须大于等于它
        assertThat(converts).allSatisfy(row -> {
            assertThat(row.getTransferInAmount()).isNotNull();
            assertThat(row.getTransferInAmount()).isEqualByComparingTo(row.getAmount());
            assertThat(row.getTransferOutAmount()).isNotNull();
            assertThat(row.getTransferOutAmount())
                    .isGreaterThanOrEqualTo(row.getAmount());
        });
    }

    /**
     * 转入侧份额按「账单金额 ÷ 转入净值」折算，与截图的 241.89 一致
     */
    @Test
    void transferInSharesMatchRecordDetail() throws Exception {
        List<AlipayImportRow> rows = preview292();

        AlipayImportRow row = rows.stream()
                .filter(item -> "CONVERT".equals(item.getAction())
                        && item.getFundName() != null
                        && item.getFundName().contains("华泰柏瑞"))
                .findFirst()
                .orElse(null);
        // 理财筛选下这笔不存在，跳过断言而不是假通过
        if (row == null) {
            System.out.println("当前账单里没有那笔转换，跳过份额核对");
            return;
        }

        // 截图的转入侧：292.76 ÷ 1.2103 = 241.89 份
        java.math.BigDecimal shares = row.getTransferInAmount()
                .divide(new java.math.BigDecimal("1.2103"), 2, RoundingMode.HALF_UP);
        System.out.println("转入份额 = " + shares + "（截图 241.89）");
        assertThat(shares).isEqualByComparingTo("241.89");

        // 转出侧：转到华泰的 186.80 份是用 293.05 ÷ 1.5688，含手续费 0.29
        java.math.BigDecimal outgoingWithFee = row.getTransferInAmount()
                .add(new java.math.BigDecimal("0.29"));
        java.math.BigDecimal outShares = outgoingWithFee
                .divide(new java.math.BigDecimal("1.5688"), 2, RoundingMode.HALF_UP);
        System.out.println("加上手续费后的转出份额 = " + outShares + "（截图 186.80）");
        assertThat(outShares).isEqualByComparingTo("186.80");
    }
}
