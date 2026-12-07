package com.lilac.domain.dto.fund;

import lombok.Data;

import java.io.Serializable;

/**
 * 账单导入时手工指定基金代码的请求，用于候选都不对或根本没匹配上的情况
 */
@Data
public class FundCodeResolveRequest implements Serializable {

    /**
     * 账单里的基金名称，仅用于回显「我要对的是哪一只」
     */
    private String fundName;

    /**
     * 使用者手工输入的 6 位基金代码
     */
    private String fundCode;

    /**
     * 手填的品种类型，留空时由后端按代码推断
     */
    private String varietyType;

    private static final long serialVersionUID = 1L;
}
