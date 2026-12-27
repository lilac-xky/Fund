package com.lilac.controller;

import com.lilac.domain.result.Result;
import com.lilac.domain.vo.EstimateBatchVO;
import com.lilac.domain.vo.MailPreviewVO;
import com.lilac.domain.vo.MailStatusVO;
import com.lilac.enums.HttpsCodeEnum;
import com.lilac.enums.SendPoint;
import com.lilac.mail.HistoricalMail;
import com.lilac.mail.MailContent;
import com.lilac.mail.MailContentBuilder;
import com.lilac.mail.MailRenderer;
import com.lilac.mail.SmtpSettingsResolver;
import com.lilac.service.EstimateService;
import com.lilac.config.FundClock;
import com.lilac.task.TaskOrchestrator;
import com.lilac.task.model.PointOutcome;
import com.lilac.utils.ThrowUtils;
import jakarta.annotation.Resource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 邮件接口，提供通道状态、内容预览与手动补发，任何返回都不含授权码
 */
@RestController
@RequestMapping("/mail")
public class MailController {

    @Resource
    private SmtpSettingsResolver smtpSettingsResolver;

    @Resource
    private MailContentBuilder mailContentBuilder;

    @Resource
    private MailRenderer mailRenderer;

    @Resource
    private EstimateService estimateService;

    @Resource
    private TaskOrchestrator taskOrchestrator;

    @Resource
    private FundClock fundClock;

    @Resource
    private HistoricalMail historicalMail;

    /**
     * 查询邮件通道是否就绪，只回「已配置 / 未配置」，不回显授权码
     */
    @GetMapping("/status")
    public Result<MailStatusVO> status() {
        MailStatusVO vo = new MailStatusVO();
        SmtpSettingsResolver.SmtpSettings settings = smtpSettingsResolver.resolve();
        vo.setReady(settings.complete());
        vo.setNote(settings.complete() ? "当前配置完整，可以测试连接" : String.join("；", settings.getMissing()));
        vo.setTestable(settings.complete());
        return Result.success(vo);
    }

    /**
     * 预览指定时点的邮件正文，便于在发信前确认排版与内容
     */
    @GetMapping("/preview")
    public Result<MailPreviewVO> preview(
            @RequestParam(value = "point", required = false, defaultValue = "PRE_CLOSE") SendPoint point,
            @RequestParam(value = "tradeDate", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate tradeDate) {
        LocalDate today = fundClock.today();
        LocalDate date = tradeDate == null ? today : tradeDate;
        ThrowUtils.throwIf(date.isAfter(today), HttpsCodeEnum.PARAMS_ERROR, "未来日期不能预览邮件");
        if (date.isBefore(today)) {
            return Result.success(historicalMail.resolve(point, date));
        }
        EstimateBatchVO estimate = point == SendPoint.EVENING ? null : estimateService.estimateBatch(null);
        MailContent content = mailContentBuilder.build(point, date, estimate, null);
        MailPreviewVO vo = new MailPreviewVO();
        vo.setSubject(mailRenderer.subject(content, false));
        vo.setHtml(mailRenderer.html(content));
        vo.setText(mailRenderer.text(content));
        return Result.success(vo);
    }

    /**
     * 手动补发指定时点的提醒，用于改好 SMTP 口令后把未送达内容补出去
     */
    @PostMapping("/resend")
    public Result<String> resend(
            @RequestParam(value = "point", required = false, defaultValue = "PRE_CLOSE") SendPoint point,
            @RequestParam(value = "tradeDate", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate tradeDate) {
        LocalDate date = tradeDate == null ? fundClock.today() : tradeDate;
        // 走明确重发路径，成功与失败都会进发送留痕，页面上才能看到「补发过、失败在哪」
        PointOutcome outcome = taskOrchestrator.redeliver(point, date);
        ThrowUtils.throwIf(!outcome.isSuccess(), HttpsCodeEnum.OPERATION_ERROR, outcome.getFailReason());
        return Result.success(outcome.getDetail());
    }
}
