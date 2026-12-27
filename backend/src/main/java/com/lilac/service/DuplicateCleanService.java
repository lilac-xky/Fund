package com.lilac.service;

import com.lilac.domain.vo.DuplicateCleanVO;
import com.lilac.domain.vo.DuplicateCleanReviewVO;
import com.lilac.domain.vo.DuplicateCleanResultVO;
import com.lilac.domain.dto.maintenance.DuplicateCleanConfirmRequest;

import java.util.List;

/**
 * 重复数据预览业务接口，确认范围未落地前不提供自动删除
 */
public interface DuplicateCleanService {

    /**
     * 预览将清理的重复批次，不写库
     *
     * @return 重复组合列表
     */
    List<DuplicateCleanVO> preview();

    /**
     * 旧无参数清理入口，缺少确认范围时拒绝写入
     *
     * @return 清理结果的文字说明
     */
    String clean();

    /**
     * 生成带短期标识的确认式清理预览，不写业务表
     *
     * @return 预览标识与分组
     */
    DuplicateCleanReviewVO review();

    /**
     * 仅清理预览中明确勾选且当前仍可验证的重复批次
     *
     * @param request 预览标识与勾选批次
     * @return 实际处理范围
     */
    DuplicateCleanResultVO confirm(DuplicateCleanConfirmRequest request);
}
