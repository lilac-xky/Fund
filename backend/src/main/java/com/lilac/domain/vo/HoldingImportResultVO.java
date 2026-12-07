package com.lilac.domain.vo;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 账单批量导入结果，逐行给出成功或失败原因，整批一个事务
 */
@Data
public class HoldingImportResultVO implements Serializable {

    /**
     * 实际写入的条数
     */
    private Integer importedCount;

    /**
     * 跳过的条数，交易号已在库里
     */
    private Integer skippedCount;

    /**
     * 逐行结果
     */
    private List<Row> rows = new ArrayList<>();

    /**
     * 整体说明
     */
    private String note;

    /**
     * 单行结果
     */
    @Data
    public static class Row implements Serializable {

        /**
         * 行内序号
         */
        private Integer seq;

        /**
         * 品种名称，便于直接看懂是哪只
         */
        private String varietyName;

        /**
         * 是否成功
         */
        private Boolean success;

        /**
         * 实际成交份额
         */
        private BigDecimal shares;

        /**
         * 实际成交净值
         */
        private BigDecimal unitPrice;

        /**
         * 失败原因，成功时为空
         */
        private String message;

        private static final long serialVersionUID = 1L;
    }

    private static final long serialVersionUID = 1L;
}
