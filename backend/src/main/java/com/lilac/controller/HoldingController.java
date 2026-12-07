package com.lilac.controller;

import com.lilac.domain.dto.holding.HoldingBatchUpdateRequest;
import com.lilac.domain.dto.holding.HoldingBuyRequest;
import com.lilac.domain.dto.holding.HoldingChangeQueryRequest;
import com.lilac.domain.dto.holding.HoldingChangeRevokeRequest;
import com.lilac.domain.dto.holding.HoldingChangeUpdateRequest;
import com.lilac.domain.dto.holding.HoldingConvertRequest;
import com.lilac.domain.dto.holding.HoldingImportRequest;
import com.lilac.domain.dto.holding.HoldingQueryRequest;
import com.lilac.domain.dto.holding.HoldingSellRequest;
import com.lilac.domain.result.Result;
import com.lilac.domain.vo.HoldingChangeVO;
import com.lilac.domain.vo.HoldingConvertVO;
import com.lilac.domain.vo.HoldingImportResultVO;
import com.lilac.domain.vo.HoldingOverviewVO;
import com.lilac.domain.vo.HoldingSummaryVO;
import com.lilac.domain.vo.HoldingVarietyVO;
import com.lilac.domain.vo.HoldingVO;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.service.HoldingImportService;
import com.lilac.service.HoldingService;
import com.lilac.utils.ThrowUtils;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 持仓接口，覆盖买入、卖出、总览、明细与变动历史
 */
@RestController
@RequestMapping("/holding")
public class HoldingController {

    @Resource
    private HoldingService holdingService;

    @Resource
    private HoldingImportService holdingImportService;

    /**
     * 统一查询持仓，各条件为空时不过滤
     */
    @PostMapping("/list")
    public Result<List<HoldingVO>> list(@RequestBody(required = false) HoldingQueryRequest request) {
        return Result.success(holdingService.listHolding(request));
    }

    /**
     * 持仓总览，按品种聚合并带出名称与最新净值
     */
    @GetMapping("/overview")
    public Result<HoldingOverviewVO> overview() {
        return Result.success(holdingService.overview());
    }

    /**
     * 已清仓品种列表，供回溯清仓基金的历史买卖并更正
     */
    @GetMapping("/closed")
    public Result<List<HoldingVarietyVO>> closed() {
        return Result.success(holdingService.closed());
    }

    /**
     * 按品种汇总持有中份额与加权成本，供消歧候选回显
     */
    @GetMapping("/summary")
    public Result<HoldingSummaryVO> summary(@RequestParam("varietyKey") String varietyKey) {
        ThrowUtils.throwIf(varietyKey == null || varietyKey.isBlank(), HttpsCodeEnum.PARAMS_ERROR, "品种业务主键不能为空");
        return Result.success(holdingService.summaryOf(varietyKey.trim()));
    }

    /**
     * 买入入库，校验失败拒绝并指出原因
     */
    @PostMapping("/buy")
    public Result<HoldingVO> buy(@RequestBody HoldingBuyRequest request) {
        return Result.success(holdingService.buy(request));
    }

    /**
     * 卖出扣减，按先进先出扣已有持仓
     */
    @PostMapping("/sell")
    public Result<List<HoldingVO>> sell(@RequestBody HoldingSellRequest request) {
        return Result.success(holdingService.sell(request));
    }

    /**
     * 基金转换，同一事务内先卖出再买入，任一步失败整笔回滚
     */
    @PostMapping("/convert")
    public Result<HoldingConvertVO> convert(@RequestBody HoldingConvertRequest request) {
        return Result.success(holdingService.convert(request));
    }

    /**
     * 账单批量导入，整批在一个事务内按成交日回放，任一行失败整批回滚
     */
    @PostMapping("/import")
    public Result<HoldingImportResultVO> importBatch(@RequestBody HoldingImportRequest request) {
        return Result.success(holdingImportService.importBatch(request));
    }

    /**
     * 更正某个持仓批次的份额、成本价与建仓日期，供录入出错时改正
     */
    @PostMapping("/batch/update")
    public Result<HoldingVO> updateBatch(@RequestBody HoldingBatchUpdateRequest request) {
        return Result.success(holdingService.updateBatch(request));
    }

    /**
     * 撤销某个持仓批次，已卖出时拒绝并提示改为更正
     */
    @PostMapping("/batch/revoke")
    public Result<Boolean> revokeBatch(@RequestBody HoldingChangeRevokeRequest request) {
        return Result.success(holdingService.revokeBatch(request));
    }

    /**
     * 更正某条变动记录：卖出改业务日期与订单净值，买入改份额、成本价与日期
     */
    @PostMapping("/change/update")
    public Result<Boolean> updateChange(@RequestBody HoldingChangeUpdateRequest request) {
        return Result.success(holdingService.updateSellChange(request));
    }

    /**
     * 删除某条变动记录，买入同时删掉对应批次；卖出须走撤销批次
     */
    @PostMapping("/change/delete")
    public Result<Boolean> deleteChange(@RequestBody HoldingChangeRevokeRequest request) {
        return Result.success(holdingService.deleteChange(request));
    }

    /**
     * 查询持仓变动历史，按时间倒序
     */
    @PostMapping("/changes")
    public Result<List<HoldingChangeVO>> changes(@RequestBody(required = false) HoldingChangeQueryRequest request) {
        return Result.success(holdingService.listChanges(request));
    }
}
