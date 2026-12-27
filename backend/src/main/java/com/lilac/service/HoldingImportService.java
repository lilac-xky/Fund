package com.lilac.service;

import com.lilac.domain.dto.holding.HoldingImportRequest;
import com.lilac.domain.vo.HoldingImportResultVO;

/**
 * 账单批量导入业务接口，按交易关联分组后在各组事务内回放
 */
public interface HoldingImportService {

    /**
     * 整批导入，按成交日与动作类型重排后逐行回放，任一行失败整批回滚
     *
     * @param request 批量导入请求
     * @return 导入结果
     */
    HoldingImportResultVO importBatch(HoldingImportRequest request);
}
