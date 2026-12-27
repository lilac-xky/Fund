package com.lilac.adapter.alipay;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 导入预览里的一行，已完成去重、退款抵消与代码匹配，等人工确认
 */
@Data
public class AlipayImportRow {

    /**
     * 行内序号，前端回传时用它定位
     */
    private Integer seq;

    /**
     * 原始交易号，提交时用于留痕与二次去重
     */
    private String tradeNo;

    /**
     * 识别出的动作
     */
    private String action;

    /**
     * 动作中文名
     */
    private String actionLabel;

    /**
     * 从账单剥出的基金名称
     */
    private String fundName;

    /**
     * 匹配到的 6 位代码，未匹配或歧义时为空
     */
    private String fundCode;

    /**
     * 匹配到的品种业务主键，需先注册才能落库
     */
    private String varietyKey;

    /**
     * 匹配到的品种名称，用于让使用者确认「识别出来的是哪一只」
     */
    private String varietyName;

    /**
     * 匹配到的品种类型，一并展示给人核对
     */
    private String varietyType;

    /**
     * 是否已经确认过身份：已注册且 confirmed 为真
     */
    private Boolean identityConfirmed;

    /**
     * 该行是否需要使用者先确认身份才能导入
     */
    private Boolean needsIdentity;

    /**
     * 匹配候选，多个时由人工选
     */
    private List<Candidate> candidates = new ArrayList<>();

    /**
     * 转换行的转入基金名称
     */
    private String targetFundName;

    /**
     * 转换转入基金匹配到的候选
     */
    private List<Candidate> targetCandidates = new ArrayList<>();

    /**
     * 金额，元
     */
    private BigDecimal amount;

    /**
     * 转换行退回余额宝的找零金额，元
     */
    private BigDecimal refundAmount;

    /**
     * 转换转出手续费，元；账单没有这一列，需人工补填才能算准份额
     */
    private BigDecimal feeAmount;

    /**
     * 转换转入金额，等于账单金额；转入份额按它除以转入净值折算
     */
    private BigDecimal transferInAmount;

    /**
     * 转换转出所得，等于账单金额加找零加手续费；转出份额按它除以转出净值反算
     */
    private BigDecimal transferOutAmount;

    /**
     * 转出侧成交净值日，按 15 点口径与交易日历换算
     */
    private LocalDate transferOutDate;

    /**
     * 转入侧成交净值日，比转出侧晚一个交易日
     */
    private LocalDate transferInDate;

    /**
     * 兼容旧字段，等于转出侧成交净值日
     */
    private LocalDate confirmDate;

    /**
     * 下单日，取交易号前 8 位
     */
    private LocalDate orderDate;

    /**
     * 下单时间，账单的创建时间不是下单时刻时为 null
     */
    private LocalDateTime orderTime;

    /**
     * 该行状态：可导入 / 待注册 / 待选择 / 未匹配 / 仅留档 / 未识别 / 已导入
     */
    private String status;

    /**
     * 状态说明，直接展示给使用者
     */
    private String reason;

    /**
     * 是否默认为勾选状态
     */
    private Boolean selectable;

    /**
     * 商品名形态是否被识别，false 时该行只是留档，不能导入
     */
    private Boolean formRecognized;

    /**
     * 该笔是否只有转入侧、没有转出侧，需要人工补一笔转出
     */
    private Boolean orphanTransfer;

    /**
     * 是否可以免人工确认：名称唯一命中已注册品种，且金额能整除当日净值到分
     */
    private Boolean autoConfirmed;

    /**
     * 账目风险提示：卖出金额大于买入金额、分红再投未记账等会让份额对不上的情形
     */
    private String ledgerWarning;

    /**
     * 该基金库里已有手工录入记录（无交易号），导入前需决定是否以账单为准替换
     */
    private Boolean hasManualRecord;

    /**
     * 该基金库里已有手工记录时的手工金额合计，元
     */
    private BigDecimal manualAmount;

    /**
     * 可明确选择替换的手工流水候选，旧请求不能据此自动删除
     */
    private List<ManualReplaceCandidate> manualReplaceCandidates;

    /**
     * 手工流水对应关系存在歧义时的说明，需使用者明确选择
     */
    private String manualMatchReason;

    /**
     * 一条待核对的手工流水候选
     */
    @Data
    public static class ManualReplaceCandidate {

        /**
         * 手工流水主键
         */
        private String id;

        /** 原手工流水的预览版本 */
        private String revision;

        /**
         * 买入或卖出
         */
        private String changeType;

        /**
         * 业务日期
         */
        private LocalDate openDate;

        /**
         * 当时金额，元
         */
        private BigDecimal amount;

        /**
         * 选择替换后的预计变化说明
         */
        private String impact;

        /**
         * 可能与该手工流水对应的全部账单交易号
         */
        private List<String> tradeNos = new ArrayList<>();

        /**
         * 可整体确认的候选方案，单笔方案只含一项交易号，汇总方案含完整明细
         */
        private List<ManualCandidateSet> candidateSets = new ArrayList<>();

        /**
         * 是否存在多个或共享候选，需要使用者明确选择
         */
        private Boolean ambiguous;

        /**
         * 歧义或选择说明，直接展示给使用者
         */
        private String reason;
    }

    /**
     * 一组可整体确认的候选账单交易号
     */
    @Data
    public static class ManualCandidateSet {

        /**
         * 同组账单的交易号
         */
        private List<String> tradeNos = new ArrayList<>();
    }

    /**
     * 候选基金
     */
    @Data
    public static class Candidate {

        /**
         * 6 位代码
         */
        private String fundCode;

        /**
         * 基金简称
         */
        private String fundName;

        /**
         * 天天基金原始类型
         */
        private String fundType;

        /**
         * 是否已在品种表注册，已注册才能直接落库
         */
        private Boolean registered;

        /**
         * 已注册时的品种业务主键
         */
        private String varietyKey;

        /**
         * 与账单名称的相似度，0 到 1，供人工判断为何匹配到这只
         */
        private Double similarity;
    }
}
