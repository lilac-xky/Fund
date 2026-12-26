package com.lilac.enums;

import lombok.Getter;

/**
 * 持仓留痕用途，区分真实交易、审计更正与撤销说明
 */
@Getter
public enum HoldingRecordType {

    /**
     * 真实交易，可进入账本回放
     */
    TRADE("真实交易"),

    /**
     * 审计更正说明，不进入回放
     */
    CORRECTION("审计更正"),

    /**
     * 撤销说明，不进入回放并排除原交易
     */
    REVOCATION("撤销说明"),

    /**
     * 旧记录无法判定，列出待复核
     */
    UNKNOWN("待复核");

    /**
     * 中文说明
     */
    private final String label;

    HoldingRecordType(String label) {
        this.label = label;
    }
}
