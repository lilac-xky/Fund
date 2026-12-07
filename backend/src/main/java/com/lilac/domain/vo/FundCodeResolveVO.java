package com.lilac.domain.vo;

import lombok.Data;

import java.io.Serializable;

/**
 * 手填代码的反查结果，回填名称供使用者核对是否为自己要的那只
 */
@Data
public class FundCodeResolveVO implements Serializable {

    /**
     * 6 位代码
     */
    private String fundCode;

    /**
     * 查到的基金名称，查不到时为空
     */
    private String fundName;

    /**
     * 基金类型，全集未收录时为空
     */
    private String fundType;

    /**
     * 是否查到
     */
    private Boolean found;

    /**
     * 该代码是否已注册成品种
     */
    private Boolean registered;

    /**
     * 已注册时的品种业务主键
     */
    private String varietyKey;

    /**
     * 提示语，说明「名字以账单为准、这里只是让你核对」
     */
    private String note;

    private static final long serialVersionUID = 1L;
}
