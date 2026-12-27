package com.lilac.domain.dto.maintenance;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 确认式重复清理请求，仅允许执行预览中明确选中的重复批次
 */
@Data
public class DuplicateCleanConfirmRequest implements Serializable {

    /**
     * 预览标识
     */
    private String previewToken;

    /**
     * 明确勾选要移除的重复批次主键
     */
    private List<Long> removeHoldingIds = new ArrayList<>();

    private static final long serialVersionUID = 1L;
}
