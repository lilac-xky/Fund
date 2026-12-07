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
import java.math.RoundingMode;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 清仓语义回归：卖出量与持有量只差舍入零头时，必须把剩余份额一并卖掉
 */
@SpringBootTest
@Transactional
class HoldingClearAllTest {

    /**
     * 测试专用品种主键，与其他用例隔离
     */
    private static final String KEY = "OF:999901";

    @Autowired
    private HoldingService holdingService;

    @Autowired
    private VarietyMapper varietyMapper;

    /**
     * 准备一个已注册且已确认的测试品种
     */
    @BeforeEach
    void setUp() {
        Variety existing = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyKey, KEY));
        if (existing != null) {
            return;
        }
        Variety variety = new Variety();
        variety.setVarietyKey(KEY);
        variety.setVarietyCode("999901");
        variety.setVarietyName("清仓语义测试基金C");
        variety.setVarietyType(VarietyType.OF);
        variety.setConfirmed(Boolean.TRUE);
        varietyMapper.insertSelective(variety);
    }

    /**
     * 分多笔买入后卖出接近全部份额，残余零头应被一并清掉
     */
    @Test
    @DisplayName("卖出量差万分之几时按清仓处理")
    void sellWithRoundingGapClearsAll() {
        buy("20.00", LocalDate.of(2026, 1, 5));
        buy("20.00", LocalDate.of(2026, 1, 6));
        buy("20.00", LocalDate.of(2026, 1, 7));

        BigDecimal held = heldShares();
        assertThat(held).isEqualByComparingTo("60.00");

        // 只卖 99.8%，模拟账单金额反算出的份额略小于真实持有
        BigDecimal sell = held.multiply(new BigDecimal("0.998")).setScale(2, RoundingMode.DOWN);
        HoldingSellRequest request = new HoldingSellRequest();
        request.setVarietyKey(KEY);
        request.setShares(sell);
        request.setTradeDate(LocalDate.of(2026, 1, 8));
        holdingService.sell(request);

        // 残渣不该留下，整个品种应已清仓
        assertThat(heldShares()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    /**
     * 差距明显时不能按清仓处理，剩余必须保留
     */
    @Test
    @DisplayName("卖出量明显不足时不按清仓处理")
    void largeGapIsNotCleared() {
        buy("20.00", LocalDate.of(2026, 2, 2));
        BigDecimal held = heldShares();

        HoldingSellRequest request = new HoldingSellRequest();
        request.setVarietyKey(KEY);
        request.setShares(held.multiply(new BigDecimal("0.5")).setScale(2, RoundingMode.HALF_UP));
        request.setTradeDate(LocalDate.of(2026, 2, 3));
        holdingService.sell(request);

        assertThat(heldShares()).isGreaterThan(held.multiply(new BigDecimal("0.4")));
    }

    /**
     * 显式传 clearAll 时直接清空，不看差额
     */
    @Test
    @DisplayName("clearAll 为真时直接清空")
    void explicitClearAll() {
        buy("20.00", LocalDate.of(2026, 3, 2));
        BigDecimal held = heldShares();

        HoldingSellRequest request = new HoldingSellRequest();
        request.setVarietyKey(KEY);
        request.setShares(held.multiply(new BigDecimal("0.5")).setScale(2, RoundingMode.HALF_UP));
        request.setTradeDate(LocalDate.of(2026, 3, 3));
        request.setClearAll(Boolean.TRUE);
        holdingService.sell(request);

        assertThat(heldShares()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    /**
     * 买一笔，直接给份额与成本价，不依赖净值库
     *
     * @param shares 份额
     * @param date   建仓日
     */
    private void buy(String shares, LocalDate date) {
        HoldingBuyRequest request = new HoldingBuyRequest();
        request.setVarietyKey(KEY);
        request.setShares(new BigDecimal(shares));
        request.setCostPrice(new BigDecimal("1.2000"));
        request.setOpenDate(date);
        holdingService.buy(request);
    }

    /**
     * 取持有中份额合计
     *
     * @return 份额
     */
    private BigDecimal heldShares() {
        BigDecimal total = holdingService.summaryOf(KEY).getTotalShares();
        return total == null ? BigDecimal.ZERO : total;
    }
}
