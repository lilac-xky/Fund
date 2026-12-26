package com.lilac.enums;

import lombok.Getter;

/**
 * 持仓留痕来源渠道
 */
@Getter
public enum HoldingSourceType {

    /**
     * 手工录入或手工转换
     */
    MANUAL("手工录入"),

    /**
     * 支付宝账单导入
     */
    ALIPAY_IMPORT("支付宝导入"),

    /**
     * 系统生成，如补录与审计说明
     */
    SYSTEM("系统生成"),

    /**
     * 旧记录来源无法确定
     */
    UNKNOWN("来源未知");

    /**
     * 中文说明
     */
    private final String label;

    HoldingSourceType(String label) {
        this.label = label;
    }
}
