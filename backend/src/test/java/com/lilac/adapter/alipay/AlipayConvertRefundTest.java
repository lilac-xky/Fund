package com.lilac.adapter.alipay;

import com.lilac.enums.AlipayAction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 转换与转换退款的配对回归，两者交易号不同，只能按「下单日 + 基金对」配
 */
class AlipayConvertRefundTest {

    /**
     * 取 data/alipay 下全部真实账单并合并动作
     *
     * @return 动作列表
     */
    private List<AlipayFundOrder> allOrders() throws Exception {
        AlipayBillParser parser = new AlipayBillParser();
        AlipayFundClassifier classifier = new AlipayFundClassifier();
        List<AlipayFundOrder> orders = new ArrayList<>();
        try (var stream = Files.list(Path.of("..", "data", "alipay"))) {
            for (Path bill : stream
                    .filter(path -> path.getFileName().toString().startsWith("alipay_record_"))
                    .sorted().toList()) {
                orders.addAll(classifier.classify(parser.parse(Files.readAllBytes(bill))));
            }
        }
        return orders;
    }

    /**
     * 每组转换都带一条退款，退款金额是净值差异的找零，应并入转换行而不是把整对丢弃
     */
    @Test
    void convertPairedWithRefund() throws Exception {
        List<AlipayFundOrder> orders = allOrders();

        long converts = orders.stream().filter(o -> o.getAction() == AlipayAction.CONVERT).count();
        long refunds = orders.stream()
                .filter(o -> o.getAction() == AlipayAction.REFUND
                        && o.getProductName() != null && o.getProductName().contains("转换至"))
                .count();
        System.out.println("转换行 " + converts + " 条，转换退款行 " + refunds + " 条");

        assertThat(converts).isPositive();
        assertThat(refunds).isPositive();

        // 逐组比对配对键是否一致；键用交易号日而非确认日，后者对 15 点后的转换会顺延
        int sameKey = 0;
        for (AlipayFundOrder convert : orders) {
            if (convert.getAction() != AlipayAction.CONVERT) {
                continue;
            }
            String key = convert.getTradeDate() + "|" + convert.getFundName() + "|"
                    + convert.getTargetFundName();
            boolean hit = orders.stream().anyMatch(other -> other.getAction() == AlipayAction.REFUND
                    && other.getProductName() != null && other.getProductName().contains("转换至")
                    && key.equals(other.getTradeDate() + "|" + other.getFundName() + "|"
                    + other.getTargetFundName()));
            if (hit) {
                sameKey++;
            } else {
                System.out.println("未配对: " + key);
            }
        }
        System.out.println("配对成功 " + sameKey + " / " + converts);
        assertThat(sameKey).isEqualTo((int) converts);
    }

    /**
     * 转换备注里的找零要解析到行上：华商那笔 18.80 元的转换另有 0.84 元退回余额宝
     */
    @Test
    void convertRefundAmountParsedFromNote() throws Exception {
        List<AlipayFundOrder> orders = allOrders();

        AlipayFundOrder target = orders.stream()
                .filter(o -> o.getAction() == AlipayAction.CONVERT
                        && "20260810001080070004880080074862".equals(o.getTradeNo()))
                .findFirst()
                .orElseThrow();

        assertThat(target.getAmount()).isEqualByComparingTo("18.80");
        assertThat(target.getRefundAmount()).isEqualByComparingTo("0.84");

        // 转入侧仍按账单金额买，找零只在转出侧计入
        AlipayFundOrder incoming = orders.stream()
                .filter(o -> o.getAction() == AlipayAction.CONVERT_IN
                        && "20260810001080070004880080074862#IN".equals(o.getTradeNo()))
                .findFirst()
                .orElseThrow();
        assertThat(incoming.getAmount()).isEqualByComparingTo("18.80");
        assertThat(incoming.getFundName()).isEqualTo("金信民兴债券C");
    }

    /**
     * 转换为「赎回 + 申购」两段：转出取 T 日、转入取 T+1，两者必须差一个交易日
     *
     * <p>依据是支付宝「记录详情」：申请 08-06 14:59，转出净值 1.5688(08-06)，
     * 转入净值 1.2103(08-07)，确认日期 08-10。同日处理会让转入侧份额算错。</p>
     */
    @Test
    void convertSidesLandOnDifferentTradingDays() throws Exception {
        List<AlipayFundOrder> orders = allOrders();

        AlipayFundOrder convert = orders.stream()
                .filter(o -> o.getAction() == AlipayAction.CONVERT
                        && "20260806001080070004880079955881".equals(o.getTradeNo()))
                .findFirst()
                .orElseThrow();

        // 下单日 8-06，创建时刻 14:54 未过 15 点，转出取当日
        assertThat(convert.getOrderDate()).isEqualTo(LocalDate.of(2026, 8, 6));
        assertThat(convert.getConfirmDate()).isEqualTo(LocalDate.of(2026, 8, 6));
        // 转入晚一个交易日
        assertThat(convert.getTransferInDate()).isEqualTo(LocalDate.of(2026, 8, 7));

        AlipayFundOrder incoming = orders.stream()
                .filter(o -> o.getAction() == AlipayAction.CONVERT_IN
                        && "20260806001080070004880079955881#IN".equals(o.getTradeNo()))
                .findFirst()
                .orElseThrow();
        assertThat(incoming.getConfirmDate()).isEqualTo(LocalDate.of(2026, 8, 7));
    }

    /**
     * 找零与手续费都要计入转出金额，少算任何一项都会让反推的份额偏小
     */
    @Test
    void refundAndFeeBothCountedInOutgoing() throws Exception {
        List<AlipayFundOrder> orders = allOrders();

        AlipayFundOrder convert = orders.stream()
                .filter(o -> o.getAction() == AlipayAction.CONVERT
                        && "20260810001080070004880080074862".equals(o.getTradeNo()))
                .findFirst()
                .orElseThrow();

        // 转出所得 = 18.80 + 0.84 = 19.64；手续费账单里没有，默认不加
        BigDecimal outgoing = convert.getAmount().add(convert.getRefundAmount());
        assertThat(outgoing).isEqualByComparingTo("19.64");
        assertThat(convert.getFeeAmount()).isNull();
    }
}
