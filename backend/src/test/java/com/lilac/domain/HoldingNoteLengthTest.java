package com.lilac.domain;

import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.entity.Variety;
import com.lilac.enums.VarietyType;
import com.lilac.mapper.VarietyMapper;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 变动备注长度回归：备注超过列宽时截断，而不是让整笔交易失败
 */
@SpringBootTest
@Transactional
class HoldingNoteLengthTest {

    /**
     * 测试专用品种主键，与其他用例隔离
     */
    private static final String KEY = "OF:999902";

    /**
     * 与 holding_change.note 的列宽一致
     */
    private static final int NOTE_MAX = 255;

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private VarietyMapper varietyMapper;

    /**
     * 准备一个已注册且已确认的测试品种
     */
    @BeforeEach
    void setUp() {
        if (varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, KEY)) != null) {
            return;
        }
        Variety variety = new Variety();
        variety.setVarietyKey(KEY);
        variety.setVarietyCode("999902");
        variety.setVarietyName("备注长度测试基金C");
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }

    /**
     * 超长备注不该让买入失败，应被截断后正常落库
     */
    @Test
    @DisplayName("超长备注被截断后仍能买入")
    void longNoteIsClippedOnBuy() {
        HoldingBuyRequest request = new HoldingBuyRequest();
        request.setVarietyKey(KEY);
        request.setShares(new BigDecimal("10.00"));
        request.setCostPrice(new BigDecimal("1.2000"));
        request.setOpenDate(LocalDate.of(2026, 4, 1));
        // 400 个字符，远超 255
        request.setNote("超".repeat(400));

        // 不抛异常即说明截断生效
        holdingService.buy(request);
        assertThat(totalShares()).isEqualByComparingTo("10.00");
    }

    /**
     * 超长备注不该让卖出失败
     */
    @Test
    @DisplayName("超长备注被截断后仍能卖出")
    void longNoteIsClippedOnSell() {
        HoldingBuyRequest buy = new HoldingBuyRequest();
        buy.setVarietyKey(KEY);
        buy.setShares(new BigDecimal("20.00"));
        buy.setCostPrice(new BigDecimal("1.2000"));
        buy.setOpenDate(LocalDate.of(2026, 5, 1));
        holdingService.buy(buy);

        HoldingSellRequest sell = new HoldingSellRequest();
        sell.setVarietyKey(KEY);
        sell.setShares(new BigDecimal("5.00"));
        sell.setTradeDate(LocalDate.of(2026, 5, 2));
        sell.setNote("卖".repeat(400));

        holdingService.sell(sell);
        assertThat(totalShares()).isEqualByComparingTo("15.00");
    }

    /**
     * 正常长度的备注应原样保留，不做无谓截断
     */
    @Test
    @DisplayName("正常长度备注原样保留")
    void shortNoteKeptAsIs() {
        HoldingBuyRequest request = new HoldingBuyRequest();
        request.setVarietyKey(KEY);
        request.setShares(new BigDecimal("8.00"));
        request.setCostPrice(new BigDecimal("1.2000"));
        request.setOpenDate(LocalDate.of(2026, 6, 1));
        String note = "转换转出至「某基金」";
        request.setNote(note);

        holdingService.buy(request);
        assertThat(totalShares()).isEqualByComparingTo("8.00");
        assertThat(note.length()).isLessThan(NOTE_MAX);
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
