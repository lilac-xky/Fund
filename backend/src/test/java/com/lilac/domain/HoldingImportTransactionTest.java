package com.lilac.domain;

import com.lilac.domain.dto.holding.HoldingImportRequest;
import com.lilac.domain.dto.holding.HoldingImportRow;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.vo.HoldingImportResultVO;
import com.lilac.enums.VarietyType;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.HoldingImportService;
import com.lilac.service.HoldingService;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 分组导入的事务与错误暴露回归：失败必须是可读原因，且只影响出问题的那只基金
 */
@SpringBootTest
@Transactional
class HoldingImportTransactionTest {

    /**
     * 测试品种，净值库里没有它的数据，用来制造「无法按金额折算」
     */
    private static final String NO_NAV_KEY = "OF:999903";

    /**
     * 测试品种，有手填份额与成本价，用来验证成功路径
     */
    private static final String OK_KEY = "OF:999904";

    @Autowired
    private HoldingImportService holdingImportService;

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private VarietyMapper varietyMapper;

    /**
     * 准备两个测试品种
     */
    @BeforeEach
    void setUp() {
        ensure(NO_NAV_KEY, "999903", "无净值测试基金C");
        ensure(OK_KEY, "999904", "可导入测试基金C");
    }

    /**
     * 缺净值导致失败时，返回的必须是那一句可读原因，而不是回滚异常
     */
    @Test
    @DisplayName("失败原因不被回滚异常掩盖")
    void failureReasonNotMaskedByRollback() {
        HoldingImportRequest request = new HoldingImportRequest();
        HoldingImportRow row = new HoldingImportRow();
        row.setSeq(1);
        row.setVarietyKey(NO_NAV_KEY);
        row.setAction("BUY");
        row.setAmount(new BigDecimal("100.00"));
        row.setTradeDate(LocalDate.of(2025, 8, 27));
        request.setRows(List.of(row));

        // 不抛 UnexpectedRollbackException，而是返回带原因的失败结果
        HoldingImportResultVO vo = holdingImportService.importBatch(request);
        assertThat(vo.getImportedCount()).isZero();
        assertThat(vo.getNote()).contains("被跳过");
        // 关键：原因必须是缺净值，不能是「系统内部错误」或回滚异常
        assertThat(vo.getNote()).doesNotContain("UnexpectedRollback");
        assertThat(vo.getRows()).hasSize(1);
        assertThat(vo.getRows().get(0).getSuccess()).isFalse();
        assertThat(vo.getRows().get(0).getMessage()).contains("净值");
    }

    /**
     * 一只基金失败时只有它自己回滚，同批其他基金照常写入
     */
    @Test
    @DisplayName("一只基金失败只跳过它自己")
    void oneFailureSkipsOnlyThatFund() {
        HoldingImportRequest request = new HoldingImportRequest();

        HoldingImportRow ok = new HoldingImportRow();
        ok.setSeq(1);
        ok.setVarietyKey(OK_KEY);
        ok.setAction("BUY");
        ok.setShares(new BigDecimal("10.00"));
        ok.setUnitPrice(new BigDecimal("1.5000"));
        ok.setTradeDate(LocalDate.of(2026, 1, 5));

        HoldingImportRow bad = new HoldingImportRow();
        bad.setSeq(2);
        bad.setVarietyKey(NO_NAV_KEY);
        bad.setAction("BUY");
        bad.setAmount(new BigDecimal("100.00"));
        bad.setTradeDate(LocalDate.of(2025, 8, 27));

        request.setRows(List.of(ok, bad));
        HoldingImportResultVO vo = holdingImportService.importBatch(request);

        assertThat(vo.getImportedCount()).isEqualTo(1);
        assertThat(vo.getSkippedCount()).isEqualTo(1);
        // 正常那只基金必须落库，不能因为别人失败而一起丢掉
        assertThat(holdingService.summaryOf(OK_KEY).getTotalShares())
                .isEqualByComparingTo("10.00");
        // 失败那只基金一条都不该写入
        assertThat(holdingService.summaryOf(NO_NAV_KEY).getHolding()).isFalse();
    }

    /**
     * 全部行都正常时整批写入成功
     */
    @Test
    @DisplayName("全部正常时整批写入")
    void allGoodWritesAll() {
        HoldingImportRequest request = new HoldingImportRequest();

        HoldingImportRow first = new HoldingImportRow();
        first.setSeq(1);
        first.setVarietyKey(OK_KEY);
        first.setAction("BUY");
        first.setShares(new BigDecimal("10.00"));
        first.setUnitPrice(new BigDecimal("1.5000"));
        first.setTradeDate(LocalDate.of(2026, 2, 2));

        HoldingImportRow second = new HoldingImportRow();
        second.setSeq(2);
        second.setVarietyKey(OK_KEY);
        second.setAction("BUY");
        second.setShares(new BigDecimal("5.00"));
        second.setUnitPrice(new BigDecimal("1.6000"));
        second.setTradeDate(LocalDate.of(2026, 2, 3));

        request.setRows(List.of(first, second));
        HoldingImportResultVO vo = holdingImportService.importBatch(request);

        assertThat(vo.getImportedCount()).isEqualTo(2);
        assertThat(holdingService.summaryOf(OK_KEY).getTotalShares())
                .isEqualByComparingTo("15.00");
    }

    /**
     * 保证测试品种存在
     *
     * @param key  业务主键
     * @param code 代码
     * @param name 名称
     */
    private void ensure(String key, String code, String name) {
        if (varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, key)) != null) {
            return;
        }
        Variety variety = new Variety();
        variety.setVarietyKey(key);
        variety.setVarietyCode(code);
        variety.setVarietyName(name);
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }
}
