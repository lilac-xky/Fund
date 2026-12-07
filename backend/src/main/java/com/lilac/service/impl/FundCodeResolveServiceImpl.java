package com.lilac.service.impl;

import com.lilac.domain.dto.fund.FundCodeResolveRequest;
import com.lilac.domain.entity.FundCatalog;
import com.lilac.domain.entity.Variety;
import com.lilac.domain.vo.FundCodeResolveVO;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.mapper.VarietyMapper;
import com.lilac.service.FundCatalogService;
import com.lilac.service.FundCodeResolveService;
import com.lilac.utils.ThrowUtils;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.regex.Pattern;

/**
 * 账单导入的代码反查实现，只查名称不注册，确认后才由确认接口落库
 */
@Slf4j
@Service
public class FundCodeResolveServiceImpl implements FundCodeResolveService {

    /**
     * 6 位数字的代码格式
     */
    private static final Pattern CODE_PATTERN = Pattern.compile("^\\d{6}$");

    @Resource
    private FundCatalogService fundCatalogService;

    @Resource
    private VarietyMapper varietyMapper;

    /**
     * 按手填代码查基金，回填名称供人核对
     *
     * @param request 反查请求
     * @return 反查结果
     */
    @Override
    public FundCodeResolveVO resolve(FundCodeResolveRequest request) {
        ThrowUtils.throwIf(request == null, HttpsCodeEnum.PARAMS_ERROR);
        String code = request.getFundCode() == null ? "" : request.getFundCode().trim();
        ThrowUtils.throwIf(!CODE_PATTERN.matcher(code).matches(), HttpsCodeEnum.PARAMS_ERROR,
                "代码必须是 6 位数字");

        FundCodeResolveVO vo = new FundCodeResolveVO();
        vo.setFundCode(code);

        // 已注册过的代码直接回品种名称，不必再查全集
        Variety registered = varietyMapper.selectOneByQuery(QueryWrapper.create()
                .eq(Variety::getVarietyCode, code));
        if (registered != null) {
            vo.setFound(Boolean.TRUE);
            vo.setRegistered(Boolean.TRUE);
            vo.setVarietyKey(registered.getVarietyKey());
            vo.setFundName(registered.getVarietyName());
            vo.setFundType(registered.getVarietyType() == null
                    ? null : registered.getVarietyType().name());
            vo.setNote("该代码已在品种表里，名称是库内记录的；账单显示的名称仍以账单为准");
            return vo;
        }

        FundCatalog catalog = fundCatalogService.findByCode(code);
        if (catalog == null && fundCatalogService.syncForMissingCode()) {
            catalog = fundCatalogService.findByCode(code);
        }
        if (catalog == null) {
            vo.setFound(Boolean.FALSE);
            vo.setRegistered(Boolean.FALSE);
            vo.setNote("基金全集里没有代码 " + code + "，请核对代码是否正确；确认不了就先跳过这一笔");
            return vo;
        }

        vo.setFound(Boolean.TRUE);
        vo.setRegistered(Boolean.FALSE);
        vo.setFundName(catalog.getFundName());
        vo.setFundType(catalog.getFundType());
        vo.setNote("名称取自基金全集，与账单显示的可能不同，这只是让你核对代码有没有输错");
        return vo;
    }
}
