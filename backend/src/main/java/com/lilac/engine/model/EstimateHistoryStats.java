package com.lilac.engine.model;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 历史误差统计，档位与可信度判定只看这几个量
 */
@Data
public class EstimateHistoryStats {

    /**
     * 参与统计的样本数
     */
    private int sampleCount;

    /**
     * 平均绝对误差，百分点
     */
    private BigDecimal mae;

    /**
     * 绝对误差的中位数，百分点；单日大误差拉不动它，档位判定以它为准
     */
    private BigDecimal medianAbsError;

    /**
     * 方向准确率，0~1；无有效样本时为 null
     */
    private BigDecimal directionAccuracy;

    /**
     * 区间覆盖率，实际值落在所给区间内的比例，0~1；无区间样本时为 null
     */
    private BigDecimal intervalCoverage;

    /**
     * 误差标准差，百分点；仅有点估计的基金才有
     */
    private BigDecimal errorSigma;

    /**
     * 区间残差标准差，百分点；按内部中心值减实际涨跌算出，混合型专用
     */
    private BigDecimal residualSigma;

    /**
     * 参与残差统计的样本数
     */
    private int residualSamples;

    /**
     * 区间半宽，等于 sigma 倍数乘误差标准差或残差标准差
     */
    private BigDecimal intervalHalfWidth;

    /**
     * 实际涨跌的标准差，即波动，百分点
     */
    private BigDecimal volatility;

    /**
     * 区间宽与波动之比，2 × 半宽 ÷ 波动；仅供观察，不再用于拦截区间输出
     */
    private BigDecimal widthRatio;

    /**
     * 连续超阈值期数，区间能否对外展示取决于它
     */
    private int consecutiveOver;

    /**
     * 构造无历史样本的统计
     *
     * @return 空统计
     */
    public static EstimateHistoryStats empty() {
        EstimateHistoryStats stats = new EstimateHistoryStats();
        stats.setSampleCount(0);
        return stats;
    }

    /**
     * 样本是否足够参与档位判定，混合型没有点估计但方向与区间够也可判定
     *
     * @param minimum 最少样本数
     * @return 足够返回 true
     */
    public boolean enough(int minimum) {
        return sampleCount >= minimum
                && (medianAbsError != null || directionAccuracy != null || intervalCoverage != null);
    }

    /**
     * 连续超阈值的下限，一天超出属于正常波动，连续两天才说明模型跟不上
     */
    private static final int CONSECUTIVE_OVER_LIMIT = 2;

    /**
     * 区间是否值得展示：有半宽、没连续超阈值、且区间覆盖率没掉到底
     *
     * @param coverageMin 区间覆盖率下限
     * @return 可展示返回 true
     */
    public boolean intervalShowable(BigDecimal coverageMin) {
        if (intervalHalfWidth == null || intervalHalfWidth.signum() <= 0) {
            return false;
        }
        // 覆盖率门槛意味着约十分之一的日子本就该落在区间外，单日超阈值是预期内的，不能据此隐藏
        if (consecutiveOver >= CONSECUTIVE_OVER_LIMIT) {
            return false;
        }
        return intervalCoverage == null || intervalCoverage.compareTo(coverageMin) >= 0;
    }
}
