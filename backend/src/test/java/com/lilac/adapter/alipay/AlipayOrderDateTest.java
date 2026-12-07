package com.lilac.adapter.alipay;

import com.lilac.enums.AlipayAction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 下单日取自交易号前缀的回归，锁定「创建时间是确认时间」这个坑
 */
class AlipayOrderDateTest {

    /**
     * 使用者最近一次导出的理财类账单，data/alipay 下取最新两份
     */
    private static List<byte[]> bills() throws Exception {
        try (var stream = Files.list(Path.of("..", "data", "alipay"))) {
            List<Path> files = stream
                    .filter(path -> path.getFileName().toString().startsWith("alipay_record_"))
                    .sorted()
                    .toList();
            List<byte[]> result = new java.util.ArrayList<>();
            for (Path file : files) {
                result.add(Files.readAllBytes(file));
            }
            return result;
        }
    }

    /**
     * 解析全部账单并合并且动作列表
     *
     * @return 动作列表
     */
    private static List<AlipayFundOrder> allOrders() throws Exception {
        AlipayBillParser parser = new AlipayBillParser();
        AlipayFundClassifier classifier = new AlipayFundClassifier();
        List<AlipayFundOrder> orders = new java.util.ArrayList<>();
        for (byte[] bytes : bills()) {
            orders.addAll(classifier.classify(parser.parse(bytes)));
        }
        return orders;
    }

    /**
     * 交易号 20260918… 的卖出，创建时间写 2026-09-21 15:28，成交净值日必须是 9-18
     */
    @Test
    void sellUsesTradeNoDate() throws Exception {
        AlipayFundOrder sell = allOrders().stream()
                .filter(order -> "20260918001080012404880012305864".equals(order.getTradeNo()))
                .findFirst()
                .orElseThrow();

        System.out.println("商品: " + sell.getProductName());
        System.out.println("下单日: " + sell.getOrderDate() + "（交易号前缀）");
        System.out.println("成交净值日: " + sell.getConfirmDate());
        System.out.println("金额: " + sell.getAmount() + " 元");

        // 实测：9-18 净值 3.7585，18.08 ÷ 3.7585 = 4.81 份，与支付宝 App 显示一致
        assertThat(sell.getOrderDate()).isEqualTo(LocalDate.of(2026, 9, 18));
        assertThat(sell.getConfirmDate()).isEqualTo(LocalDate.of(2026, 9, 18));
        BigDecimal shares = sell.getAmount()
                .divide(new BigDecimal("3.7585"), 2, RoundingMode.HALF_UP);
        System.out.println("按 9-18 净值折算份额: " + shares + "（App 显示 4.81）");
        assertThat(shares).isEqualByComparingTo("4.81");
    }

    /**
     * 只有卖出的创建时间会与交易号日不同；买入与转换全部同日
     *
     * <p>卖出里少数几笔当天到账，创建日与下单日自然相同，这属于正常，
     * 所以断言的是「绝大多数不同日」而不是「全部不同日」。</p>
     */
    @Test
    void onlySellDiffersFromCreatedDate() throws Exception {
        List<AlipayFundOrder> orders = allOrders();

        long buyDiff = differing(orders, AlipayAction.BUY);
        long convertDiff = differing(orders, AlipayAction.CONVERT);
        long sellDiff = differing(orders, AlipayAction.SELL);
        long sellTotal = orders.stream().filter(o -> o.getAction() == AlipayAction.SELL).count();

        System.out.println("买入不同日 " + buyDiff + " / 转换不同日 " + convertDiff
                + " / 卖出不同日 " + sellDiff + "（卖出共 " + sellTotal + "）");

        // 买入与转换必须全部同日
        assertThat(buyDiff).isZero();
        assertThat(convertDiff).isZero();
        // 卖出绝大多数不同日：少数当天到账的会同日，但不应超过一成
        assertThat(sellTotal).isPositive();
        assertThat(sellDiff).isGreaterThan((long) (sellTotal * 0.9));
        assertThat(sellDiff).isLessThanOrEqualTo(sellTotal);
    }

    /**
     * 卖出即使创建时刻过 15 点，成交净值日也固定取下单日，不做顺延
     */
    @Test
    void sellIsNotPushedByCutoff() throws Exception {
        AlipayFundOrder sell = allOrders().stream()
                .filter(order -> "20260918001080012404880012305864".equals(order.getTradeNo()))
                .findFirst()
                .orElseThrow();

        // 创建时刻 15:28 已过 15 点，若按买入口径会顺延到 9-21
        assertThat(sell.getCreatedTime().toLocalTime())
                .isAfter(java.time.LocalTime.of(15, 0));
        assertThat(sell.getConfirmDate()).isEqualTo(LocalDate.of(2026, 9, 18));
    }

    /**
     * 统计某类动作里「交易号日与创建日不同」的条数
     *
     * @param orders 动作列表
     * @param action 动作类型
     * @return 条数
     */
    private long differing(List<AlipayFundOrder> orders, AlipayAction action) {
        return orders.stream()
                .filter(order -> order.getAction() == action)
                .filter(order -> order.getCreatedTime() != null)
                .filter(order -> order.getTradeDate() != null)
                .filter(order -> !order.getCreatedTime().toLocalDate().equals(order.getTradeDate()))
                .count();
    }
}
