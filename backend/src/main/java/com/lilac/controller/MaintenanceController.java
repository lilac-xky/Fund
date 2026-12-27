package com.lilac.controller;

import com.lilac.domain.result.Result;
import com.lilac.domain.vo.DuplicateCleanVO;
import com.lilac.domain.vo.DuplicateCleanReviewVO;
import com.lilac.domain.vo.DuplicateCleanResultVO;
import com.lilac.domain.dto.maintenance.DuplicateCleanConfirmRequest;
import com.lilac.service.DuplicateCleanService;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 重复数据清理接口，找出并删除完全重复的持仓批次与变动记录
 */
@RestController
@RequestMapping("/maintenance")
public class MaintenanceController {

    @Resource
    private DuplicateCleanService duplicateCleanService;

    /**
     * 预览重复批次，不写库
     */
    @GetMapping("/duplicate/preview")
    public Result<List<DuplicateCleanVO>> preview() {
        return Result.success(duplicateCleanService.preview());
    }

    /**
     * 旧无参数清理入口，安全闸门未通过时由业务异常统一返回拒绝原因
     */
    @PostMapping("/duplicate/clean")
    public Result<String> clean() {
        return Result.success(duplicateCleanService.clean());
    }

    /**
     * 生成确认式清理预览与短期标识，不写业务表
     */
    @GetMapping("/duplicate/review")
    public Result<DuplicateCleanReviewVO> review() {
        return Result.success(duplicateCleanService.review());
    }

    /**
     * 按预览标识与明确勾选执行重复清理
     */
    @PostMapping("/duplicate/clean-confirm")
    public Result<DuplicateCleanResultVO> confirm(@org.springframework.web.bind.annotation.RequestBody
                                                  DuplicateCleanConfirmRequest request) {
        return Result.success(duplicateCleanService.confirm(request));
    }
}
