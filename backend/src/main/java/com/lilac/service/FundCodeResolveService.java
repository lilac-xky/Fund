package com.lilac.service;

import com.lilac.domain.dto.fund.FundCodeResolveRequest;
import com.lilac.domain.vo.FundCodeResolveVO;

/**
 * 账单导入的代码反查业务，使用者手填代码后回填名称供核对
 */
public interface FundCodeResolveService {

    /**
     * 按手填代码查基金，回填名称供人核对；不注册品种，确认后才注册
     *
     * @param request 反查请求
     * @return 反查结果
     */
    FundCodeResolveVO resolve(FundCodeResolveRequest request);
}
