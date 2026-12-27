package com.lilac.mail;

import com.lilac.adapter.probe.SourceEventRecorder;
import com.lilac.domain.vo.CalibrationResultVO;
import com.lilac.domain.vo.EstimateBatchVO;
import com.lilac.domain.vo.MailPreviewVO;
import jakarta.annotation.Resource;
import com.lilac.enums.SendPoint;
import com.lilac.task.ReminderDeliveryException;
import com.lilac.task.ReminderMailPort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * 时点提醒邮件的实现，四个时点共用一条组装、发送、失败留存与补发链路，只有正文详略随时点变化
 */
@Slf4j
@Component
public class ReminderMailService implements ReminderMailPort {

    private static final int RESEND_LIMIT = 5;
    private static final String SOURCE = "smtp";

    private final MailProperties mailProperties;

    private final MailContentBuilder contentBuilder;

    private final MailRenderer renderer;

    private final SmtpMailSender mailSender;

    private final SmtpSettingsResolver settingsResolver;

    private final MailArchive archive;

    private final SourceEventRecorder sourceEventRecorder;

    @Resource
    private HistoricalMail historicalMail;

    /**
     * 注入邮件链路的全部环节，任何一个环节失败都按发送失败处理
     *
     * @param mailProperties   邮件配置
     * @param contentBuilder   内容装配
     * @param renderer         渲染
     * @param mailSender       SMTP 发送
     * @param settingsResolver SMTP 参数解析
     * @param archive          失败留存
     * @param sourceEventRecorder 发送留痕，健康页要能看到「邮件通道现在通不通」
     */
    public ReminderMailService(MailProperties mailProperties, MailContentBuilder contentBuilder,
                               MailRenderer renderer, SmtpMailSender mailSender,
                               SmtpSettingsResolver settingsResolver, MailArchive archive,
                               SourceEventRecorder sourceEventRecorder) {
        this.mailProperties = mailProperties;
        this.contentBuilder = contentBuilder;
        this.renderer = renderer;
        this.mailSender = mailSender;
        this.settingsResolver = settingsResolver;
        this.archive = archive;
        this.sourceEventRecorder = sourceEventRecorder;
    }

    /**
     * 产出并发送指定时点的提醒，失败时留存正文后抛出，由编排层记失败留痕
     *
     * @param point       时点
     * @param tradeDate   交易日
     * @param estimate    当日预估总览，晚上时点为空
     * @param calibration 晚间校准结果，其余时点为空
     * @param resend      是否携带此前未送达内容的补发
     * @return 发送成功的正文留存路径，留存失败为空
     */
    @Override
    public String send(SendPoint point, LocalDate tradeDate, EstimateBatchVO estimate,
                       CalibrationResultVO calibration, boolean resend) {
        assertMailEnabled();
        MailContent content = contentBuilder.build(point, tradeDate, estimate, calibration);
        List<MailArchive.Pending> pending = pendingFor(tradeDate, resend);
        return deliver(point, tradeDate, renderer.subject(content, !pending.isEmpty()),
                renderer.html(content), renderer.text(content), pending);
    }

    /**
     * 投递与历史预览共用的归档或固定留存正文
     */
    @Override
    public String sendHistorical(SendPoint point, LocalDate tradeDate, boolean resend) {
        assertMailEnabled();
        MailPreviewVO body = historicalMail.resolve(point, tradeDate);
        List<MailArchive.Pending> pending = pendingFor(tradeDate, resend);
        String subject = body.getSubject();
        if (!pending.isEmpty() && !subject.startsWith("【补发】")) {
            subject = "【补发】" + subject;
        }
        return deliver(point, tradeDate, subject, body.getHtml(), body.getText(), pending);
    }

    /**
     * 在产出正文前检查投递开关
     */
    private void assertMailEnabled() {
        if (!mailProperties.isEnabled()) {
            throw new ReminderDeliveryException("邮件开关已关闭（fund.mail.enabled=false）", null);
        }
    }

    /**
     * 取本次应附带的未送达摘要
     */
    private List<MailArchive.Pending> pendingFor(LocalDate tradeDate, boolean resend) {
        return resend ? archive.pendingResend(tradeDate, RESEND_LIMIT) : List.of();
    }

    /**
     * 发送已组装的正文并留存成功或失败归档
     */
    private String deliver(SendPoint point, LocalDate tradeDate, String subject, String html,
                           String text, List<MailArchive.Pending> pending) {
        SmtpSettingsResolver.SmtpSettings settings = settingsResolver.resolve();
        if (!pending.isEmpty()) {
            List<String> summaries = pending.stream().map(MailArchive.Pending::getSummary).toList();
            text = text + System.lineSeparator() + resendText(summaries);
            html = html.replace("</div></body></html>", resendHtml(summaries) + "</div></body></html>");
        }
        try {
            if (!settings.complete()) {
                throw new IllegalStateException("SMTP 参数不完整：" + String.join("；", settings.getMissing()));
            }
            mailSender.send(settings, subject, html, text);
            // 发出去之后才标记，发送失败时这些失败件要留到下次继续补
            archive.markResent(pending);
            sourceEventRecorder.success(SOURCE, point.name());
            log.info("时点提醒已发送 {} {} 收件人 {} 个 补发 {} 封", point, tradeDate,
                    settings.getRecipients().size(), pending.size());
        } catch (RuntimeException e) {
            sourceEventRecorder.failure(SOURCE, point.name(),
                    SourceEventRecorder.FailureKind.NETWORK, reason(e));
            // 发不出去时先把内容落盘，页面上才有东西可看、下次才有东西可补发
            String path = archive.save(tradeDate, point, "failed", subject, html, text);
            log.warn("时点提醒发送失败 {} {}：{}，内容留存 {}", point, tradeDate, e.getMessage(), path);
            throw new ReminderDeliveryException("邮件未送达：" + reason(e), path);
        }
        return archive.save(tradeDate, point, "sent", subject, html, text);
    }

    /**
     * 判断邮件通道是否就绪，供页面提示「已配置 / 未配置」而不回显授权码
     *
     * @return 就绪返回 true
     */
    public boolean ready() {
        if (!mailProperties.isEnabled()) {
            return false;
        }
        return settingsResolver.resolve().complete();
    }

    /**
     * 邮件通道状态说明，只描述缺什么，不出现授权码内容
     *
     * @return 说明文字
     */
    public String statusNote() {
        if (!mailProperties.isEnabled()) {
            return "邮件开关已关闭";
        }
        SmtpSettingsResolver.SmtpSettings settings = settingsResolver.resolve();
        return settings.complete() ? "邮件通道已就绪" : String.join("；", settings.getMissing());
    }

    /**
     * 拼纯文本版补发段
     *
     * @param pending 未送达摘要
     * @return 补发段
     */
    private String resendText(List<String> pending) {
        StringBuilder builder = new StringBuilder(System.lineSeparator()).append("【此前未送达的提醒】");
        builder.append(System.lineSeparator());
        for (String item : pending) {
            builder.append("  ").append(item).append(System.lineSeparator());
        }
        builder.append("  以上为上次发送失败的提醒，正文已留存在服务器 data/mail 目录。");
        return builder.toString();
    }

    /**
     * 拼 HTML 版补发段
     *
     * @param pending 未送达摘要
     * @return 补发段
     */
    private String resendHtml(List<String> pending) {
        StringBuilder builder = new StringBuilder("<h3 style=\"font-size:15px;margin:16px 0 6px;\">此前未送达的提醒</h3>")
                .append("<ul style=\"font-size:13px;line-height:1.8;margin:0 0 8px;padding-left:18px;\">");
        for (String item : pending) {
            builder.append("<li>").append(item).append("</li>");
        }
        builder.append("</ul><p style=\"font-size:12px;color:#8a919f;margin:0;\">")
                .append("以上为上次发送失败的提醒，正文已留存在服务器 data/mail 目录。</p>");
        return builder.toString();
    }

    /**
     * 取异常的可读原因，空消息时退回异常类型名
     *
     * @param e 异常
     * @return 原因
     */
    private String reason(RuntimeException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
