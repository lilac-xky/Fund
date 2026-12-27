package com.lilac.domain.dto.holding;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 一条原手工流水与账单交易号的显式对应关系
 */
@Data
public class HoldingImportMatch implements Serializable {

    /**
     * 原手工流水主键，按字符串传输避免雪花 ID 失真
     */
    private String changeId;

    /**
     * 原手工流水的预览版本
     */
    private String revision;

    /**
     * 与原手工流水对应的账单交易号，单笔方案一项、汇总方案需完整一组
     */
    private List<String> tradeNos = new ArrayList<>();

    private static final long serialVersionUID = 1L;
}
