package com.lilac.domain.vo;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 确认式重复清理实际处理范围
 */
@Data
public class DuplicateCleanResultVO implements Serializable {

    /**
     * 已删除批次主键
     */
    private List<Long> removedHoldingIds = new ArrayList<>();

    /**
     * 已删除关联流水主键
     */
    private List<Long> removedChangeIds = new ArrayList<>();

    /**
     * 已重算回放的品种
     */
    private List<String> rebuiltVarietyKeys = new ArrayList<>();

    /**
     * 结果说明
     */
    private String message;

    private static final long serialVersionUID = 1L;
}
