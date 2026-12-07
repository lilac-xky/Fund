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
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 身份识别字段的回归：每行都要能看出「系统认成了哪一只」以及是否需要确认
 */
class AlipayIdentityFieldTest {

    /**
     * 汇总真实账单的待确认行
     *
     * @return 待确认行
     */
    private List<AlipayImportRow> previewAll() throws Exception {
        AlipayImportServiceImpl service = new AlipayImportServiceImpl();

        TaskProperties properties = new TaskProperties();
        properties.setHolidays(List.of());
        TradingDayResolver resolver = TradingDayResolver.weekendOnly();
        ReflectionTestUtils.setField(resolver, "taskProperties", properties);

        ReflectionTestUtils.setField(service, "alipayBillParser", new AlipayBillParser());
        ReflectionTestUtils.setField(service, "alipayFundClassifier",
                new AlipayFundClassifier(resolver));
        ReflectionTestUtils.setField(service, "fundNameMatcher", new FundNameMatcher());

        FundCatalogService catalogService = mock(FundCatalogService.class);
        when(catalogService.searchByName(anyString(), anyInt())).thenReturn(List.of());
        when(catalogService.listAllNames()).thenReturn(List.of());
        when(catalogService.findByCode(anyString())).thenReturn(null);
        when(catalogService.syncForMissingCode()).thenReturn(false);
        ReflectionTestUtils.setField(service, "fundCatalogService", catalogService);

        VarietyMapper varietyMapper = mock(VarietyMapper.class);
        when(varietyMapper.selectListByQuery(any())).thenReturn(List.of());
        when(varietyMapper.selectOneByQuery(any())).thenReturn(null);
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
     * 每一行都必须带 needsIdentity，前端据此决定是否拦下提交
     */
    @Test
    void everyRowCarriesIdentityFlags() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        assertThat(rows).isNotEmpty();
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.getNeedsIdentity()).as("needsIdentity 不能为空").isNotNull();
            assertThat(row.getIdentityConfirmed()).as("identityConfirmed 不能为空").isNotNull();
        });
    }

    /**
     * 分红与未识别行不该被要求确认身份
     */
    @Test
    void dividendAndUnknownDoNotNeedIdentity() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        assertThat(rows).filteredOn(row -> "CASH_DIVIDEND".equals(row.getAction()))
                .allMatch(row -> Boolean.FALSE.equals(row.getNeedsIdentity()));
        assertThat(rows).filteredOn(row -> Boolean.FALSE.equals(row.getFormRecognized()))
                .allMatch(row -> Boolean.FALSE.equals(row.getNeedsIdentity()));
    }

    /**
     * 品种表为空时，所有要写入持仓的行都应标为需要确认身份
     */
    @Test
    void unmatchedRowsAlsoNeedIdentity() throws Exception {
        List<AlipayImportRow> rows = previewAll();

        // 全集与品种都用桩返回空，故所有买卖与转换行都匹配不上
        List<AlipayImportRow> writes = rows.stream()
                .filter(row -> !"CASH_DIVIDEND".equals(row.getAction()))
                .filter(row -> Boolean.TRUE.equals(row.getFormRecognized()))
                .toList();
        assertThat(writes).isNotEmpty();
        // 没匹配上行同样要进身份栏，否则用户没有地方去指定代码
        assertThat(writes).allMatch(row -> Boolean.TRUE.equals(row.getNeedsIdentity()));
        // 未匹配行的「识别为」应回退成账单名，至少能看出是哪只基金
        assertThat(writes).filteredOn(row -> row.getVarietyKey() == null)
                .allMatch(row -> row.getVarietyName() != null
                        && row.getVarietyName().equals(row.getFundName()));
    }
}
