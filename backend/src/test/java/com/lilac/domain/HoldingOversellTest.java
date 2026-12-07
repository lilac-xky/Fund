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
 * 卖出超额的处理回归：小额超出按清仓处理，大额超出必须报错
 */
@SpringBootTest
@Transactional
class HoldingOversellTest {

    /**
     * 测试品种主键
     */
    private static final String KEY = "OF:999905";

    @Autowired
    private HoldingImportService holdingImportService;

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private VarietyMapper varietyMapper;

    /**
     * 准备测试品种
     */
    @BeforeEach
    void setUp() {
        if (varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, KEY)) != null) {
            return;
        }
        Variety variety = new Variety();
        variety.setVarietyKey(KEY);
        variety.setVarietyCode("999905");
        variety.setVarietyName("超额卖出测试基金C");
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }

    /**
     * 明确的份额卖出不受影响，正常扣减
     */
    @Test
    @DisplayName("按份额卖出正常扣减")
    void sellBySharesWorks() {
        buyByShares("20.00", LocalDate.of(2026, 1, 5));

        HoldingImportRow sell = new HoldingImportRow();
        sell.setSeq(1);
        sell.setVarietyKey(KEY);
        sell.setAction("SELL");
        sell.setShares(new BigDecimal("8.00"));
        sell.setUnitPrice(new BigDecimal("1.2000"));
        sell.setTradeDate(LocalDate.of(2026, 1, 6));

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(sell));
        HoldingImportResultVO vo = holdingImportService.importBatch(request);

        assertThat(vo.getImportedCount()).isEqualTo(1);
        assertThat(totalShares()).isEqualByComparingTo("12.00");
    }

    /**
     * 大额超出必须报错，不能被当成清仓吞掉
     */
    @Test
    @DisplayName("大额超出不被当成清仓")
    void largeOversellRejected() {
        buyByShares("10.00", LocalDate.of(2026, 3, 2));

        // 申请卖 50 份，远超持有的 10 份
        HoldingImportRow sell = new HoldingImportRow();
        sell.setSeq(1);
        sell.setVarietyKey(KEY);
        sell.setAction("SELL");
        sell.setShares(new BigDecimal("50.00"));
        sell.setUnitPrice(new BigDecimal("1.2000"));
        sell.setTradeDate(LocalDate.of(2026, 3, 3));

        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(sell));
        HoldingImportResultVO vo = holdingImportService.importBatch(request);

        assertThat(vo.getImportedCount()).isZero();
        assertThat(vo.getNote()).contains("整批未写入");
        // 拒绝后持仓不该被改动
        assertThat(totalShares()).isEqualByComparingTo("10.00");
    }

    /**
     * 买一笔
     *
     * @param shares 份额
     * @param date   建仓日
     */
    private void buyByShares(String shares, LocalDate date) {
        HoldingImportRow buy = new HoldingImportRow();
        buy.setSeq(0);
        buy.setVarietyKey(KEY);
        buy.setAction("BUY");
        buy.setShares(new BigDecimal(shares));
        buy.setUnitPrice(new BigDecimal("1.2000"));
        buy.setTradeDate(date);
        HoldingImportRequest request = new HoldingImportRequest();
        request.setRows(List.of(buy));
        holdingImportService.importBatch(request);
    }

    /**
     * 取持有中份额合计
     *
     * @return 份额
     */
    private BigDecimal totalShares() {
        BigDecimal total = holdingService.summaryOf(KEY).getTotalShares();
        return total == null ? BigDecimal.ZERO : total;
    }
}
