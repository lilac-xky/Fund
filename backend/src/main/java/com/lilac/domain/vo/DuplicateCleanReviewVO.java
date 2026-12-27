package com.lilac.domain.vo;

import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 确认式重复清理预览，带短期预览标识与分组明细
 */
@Data
public class DuplicateCleanReviewVO implements Serializable {

    /**
     * 本次预览标识，仅可确认一次且过期失效
     */
    private String previewToken;

    /**
     * 预览过期时间
     */
    private LocalDateTime expiresAt;

    /**
     * 重复分组
     */
    private List<DuplicateCleanVO> groups = new ArrayList<>();

    private static final long serialVersionUID = 1L;
}
