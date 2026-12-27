package com.lilac.mail;

import cn.hutool.core.util.EscapeUtil;
import com.lilac.domain.vo.BondAdvisoryVO;
import com.lilac.domain.vo.CalibrationGapVO;
import com.lilac.domain.vo.CalibrationItemVO;
import com.lilac.domain.vo.CalibrationResultVO;
import com.lilac.domain.vo.DividendAdvisoryVO;
import com.lilac.domain.vo.GridAdvisoryVO;
import com.lilac.domain.vo.IndicatorAdvisoryVO;
import com.lilac.enums.SendPoint;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 邮件渲染，同一份模型同时产出 HTML 与纯文本，手机端优先读 HTML、客户端不支持时退回纯文本
 */
@Slf4j
@Component
public class MailRenderer {

    /**
     * 同屏必须出现的误差说明，正文与页脚各放一次
     */
    public static final String DISCLAIMER = "预估基于重仓股与指数推算，与实际净值存在误差";

    /**
     * 渲染邮件主题，日期与状态一眼可见
     *
     * @param content 邮件模型
     * @param resend  是否补发
     * @return 邮件主题
     */
    public String subject(MailContent content, boolean resend) {
        String prefix = resend ? "【补发】" : "";
        String title = content.getPoint() == null ? "收盘前提醒" : content.getPoint().getMailTitle();
        if (content.empty()) {
            return prefix + "Fund " + content.getTradeDate() + " 未配置持仓，" + title + "改发提示";
        }
        return prefix + "Fund " + content.getTradeDate() + " " + title;
    }

    /**
     * 渲染 HTML 正文，表格与段落均为内联样式，手机端直接可读
     *
     * @param content 邮件模型
     * @return HTML 正文
     */
    public String html(MailContent content) {
        StringBuilder builder = new StringBuilder();
        builder.append("<!DOCTYPE html><html><head><meta charset=\"UTF-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>").append(escape(subject(content, false))).append("</title></head>")
                .append("<body style=\"margin:0;padding:16px;background:#f5f6f8;")
                .append("font-family:-apple-system,'PingFang SC','Microsoft YaHei',sans-serif;color:#1f2329;\">")
                .append("<div style=\"max-width:720px;margin:0 auto;background:#fff;border-radius:8px;padding:16px;\">");
        if (content.empty()) {
            appendEmptyNotice(builder, content);
        } else if (content.getPoint() == SendPoint.EVENING) {
            appendHeader(builder, content);
            appendSourceNoticeHtml(builder, content);
            appendCalibrationSection(builder, content);
            appendFooter(builder, content);
        } else {
            appendHeader(builder, content);
            appendSourceNoticeHtml(builder, content);
            appendEstimateTable(builder, content);
            appendUnavailableSection(builder, content);
            if (content.fullSections()) {
                if (!content.getDividendSummary().isEmpty()) appendDividendSection(builder, content);
                if (!content.getGridSummary().isEmpty()) appendGridSection(builder, content);
                if (!content.getBondSummary().isEmpty()) appendBondSection(builder, content);
                if (!content.getIndicatorSummary().isEmpty()) appendIndicatorSection(builder, content);
                if (!content.getLessonSummary().isEmpty()) appendLessonSection(builder, content);
            }
            appendFooter(builder, content);
        }
        builder.append("</div></body></html>");
        return builder.toString();
    }

    /**
     * 渲染纯文本兜底正文，结构与 HTML 一致，弱网或纯文本客户端也能读全
     *
     * @param content 邮件模型
     * @return 纯文本正文
     */
    public String text(MailContent content) {
        List<String> lines = new ArrayList<>();
        if (content.empty()) {
            String title = content.getPoint() == null ? "收盘前提醒" : content.getPoint().getMailTitle();
            lines.add("Fund " + title + " " + content.getTradeDate());
            lines.add("");
            lines.add("尚未录入任何持仓，本次不发常规提醒。");
            lines.add("请先到页面录入持仓，录入后各时点会收到含预估与建议的邮件。");
            lines.add("");
            lines.add(DISCLAIMER);
            return String.join(System.lineSeparator(), lines);
        }
        String title = content.getPoint() == null ? "收盘前提醒" : content.getPoint().getMailTitle();
        lines.add("Fund " + title + " " + content.getTradeDate());
        lines.add("数据截止：" + dataCutoff(content) + "    行情日期：" + text(content.getQuoteDate()));
        if (content.getSourceNotice() != null && !content.getSourceNotice().isBlank()) {
            lines.add("数据来源：" + content.getSourceNotice());
        }
        lines.add("");
        if (content.getPoint() == SendPoint.EVENING) {
            appendCalibrationText(lines, content.getCalibration());
            lines.add("");
            lines.add("【风险说明】");
            lines.add("  " + DISCLAIMER + "，建议金额仅供参考，买卖仍由本人执行。");
            return String.join(System.lineSeparator(), lines);
        }
        lines.add("【持仓预估】");
        if (content.getItems().isEmpty()) {
            lines.add("  今日无基金可给出预估，原因见下方「无法预估」。");
        }
        for (MailContent.Item item : content.getItems()) {
            lines.add("  " + item.getCode() + " " + item.getName() + "（" + text(item.getCategory()) + "）"
                    + " " + changeText(item) + " 可信度 " + text(item.getConfidence())
                    + " 档位 " + text(item.getTier()));
        }
        if (content.getOverallChange() != null) {
            lines.add("  整体：" + percent(content.getOverallChange())
                    + (content.getOverallNote() == null ? "" : "（" + content.getOverallNote() + "）"));
        }
        lines.add("");
        lines.add("【无法预估】");
        if (content.getUnavailableItems().isEmpty()) {
            lines.add("  无");
        }
        for (MailContent.Item item : content.getUnavailableItems()) {
            lines.add("  " + item.getCode() + " " + item.getName() + "：" + text(item.getUnavailableReason()));
        }
        // 策略类段落只进收盘前那封，与 HTML 保持同源
        if (content.fullSections()) {
            if (!content.getDividendSummary().isEmpty()) {
                DividendAdvisoryVO advisory = content.getDividendAdvisory();
                lines.add("");
                if (advisory != null && advisory.getTotalAddAmount() != null
                        && advisory.getTotalReduceAmount() != null) {
                    lines.add("买入合计 " + money(advisory.getTotalAddAmount()) + "　卖出合计 "
                            + money(advisory.getTotalReduceAmount()));
                }
                lines.add("【策略提醒】");
                content.getDividendSummary().forEach(summary -> lines.add("  " + summary));
            }
            if (!content.getGridSummary().isEmpty()) {
                GridAdvisoryVO advisory = content.getGridAdvisory();
                lines.add("");
                if (advisory != null && advisory.getTotalBuyAmount() != null
                        && advisory.getTotalSellAmount() != null) {
                    lines.add("网格买入合计 " + money(advisory.getTotalBuyAmount()) + "　卖出合计 "
                            + money(advisory.getTotalSellAmount()));
                }
                lines.add("【网格提醒】");
                content.getGridSummary().forEach(summary -> lines.add("  " + summary));
            }
            if (!content.getBondSummary().isEmpty()) {
                lines.add("");
                lines.add("【债券监控】");
                content.getBondSummary().forEach(summary -> lines.add("  " + summary));
            }
            if (!content.getIndicatorSummary().isEmpty()) {
                lines.add("");
                lines.add("【技术指标】");
                content.getIndicatorSummary().forEach(summary -> lines.add("  " + summary));
            }
            if (!content.getLessonSummary().isEmpty()) {
                lines.add("");
                lines.add("【历史教训警示】");
                content.getLessonSummary().forEach(summary -> lines.add("  " + summary));
            }
        }
        lines.add("");
        lines.add("【风险说明】");
        lines.add("  " + DISCLAIMER + "，建议金额仅供参考，买卖仍由本人执行。");
        return String.join(System.lineSeparator(), lines);
    }

    /**
     * 拼晚间校准的纯文本段，逐只误差与缺口都不省略
     *
     * @param lines       行列表
     * @param calibration 校准结果，可为空
     */
    private void appendCalibrationText(List<String> lines, CalibrationResultVO calibration) {
        lines.add("【晚间校准】");
        if (calibration == null) {
            lines.add("  本次没有返回校准结果，请到复盘页查看。");
            return;
        }
        lines.add("  对照 " + num(calibration.getCalibratedCount()) + " 只，超阈值 "
                + num(calibration.getOverThresholdCount()) + " 只，缺口 " + num(calibration.getGapCount()) + " 只");
        for (CalibrationItemVO item : safe(calibration.getItems())) {
            lines.add("  " + item.getVarietyCode() + " " + text(item.getVarietyName())
                    + " 预估 " + percent(item.getEstimatedChange())
                    + " 实际 " + percent(item.getActualChange())
                    + " 误差 " + percent(item.getErrorValue())
                    + (Boolean.TRUE.equals(item.getOverThreshold()) ? "（超阈值）" : ""));
        }
        if (!safe(calibration.getGaps()).isEmpty()) {
            lines.add("  未能校准：");
            for (CalibrationGapVO gap : safe(calibration.getGaps())) {
                lines.add("    " + gap.getVarietyCode() + " " + text(gap.getVarietyName()) + "："
                        + text(gap.getReason()));
            }
        }
        if (calibration.getNotice() != null && !calibration.getNotice().isBlank()) {
            lines.add("  说明：" + calibration.getNotice());
        }
    }

    /**
     * 渲染晚间校准段，逐只对照与缺口都列，没出数时说清原因
     *
     * @param builder     正文构建器
     * @param content     邮件模型
     */
    private void appendCalibrationSection(StringBuilder builder, MailContent content) {
        CalibrationResultVO calibration = content.getCalibration();
        builder.append("<h3 style=\"font-size:15px;margin:12px 0 6px;\">晚间校准</h3>");
        if (calibration == null) {
            builder.append("<p style=\"font-size:13px;color:#8a919f;margin:0 0 8px;\">")
                    .append("本次没有返回校准结果，请到复盘页查看。</p>");
            return;
        }
        builder.append("<p style=\"font-size:13px;margin:0 0 8px;color:#40474f;\">对照 <strong>")
                .append(num(calibration.getCalibratedCount())).append("</strong> 只，超阈值 <strong>")
                .append(num(calibration.getOverThresholdCount())).append("</strong> 只，缺口 <strong>")
                .append(num(calibration.getGapCount())).append("</strong> 只</p>");
        if (!safe(calibration.getItems()).isEmpty()) {
            builder.append("<table style=\"width:100%;border-collapse:collapse;font-size:13px;\">")
                    .append("<thead><tr style=\"background:#f0f2f5;\">")
                    .append("<th style=\"text-align:left;padding:6px;\">基金</th>")
                    .append("<th style=\"text-align:right;padding:6px;\">预估</th>")
                    .append("<th style=\"text-align:right;padding:6px;\">实际</th>")
                    .append("<th style=\"text-align:right;padding:6px;\">误差</th>")
                    .append("</tr></thead><tbody>");
            for (CalibrationItemVO item : safe(calibration.getItems())) {
                boolean over = Boolean.TRUE.equals(item.getOverThreshold());
                builder.append("<tr style=\"border-bottom:1px solid #eef0f3;\">")
                        .append("<td style=\"padding:6px;\">").append(escape(item.getVarietyCode()))
                        .append(" ").append(escape(text(item.getVarietyName())))
                        .append(over ? " <span style=\"color:#c0392b;\">超阈值</span>" : "")
                        .append("</td>")
                        .append("<td style=\"padding:6px;text-align:right;\">").append(escape(percent(item.getEstimatedChange())))
                        .append("</td>")
                        .append("<td style=\"padding:6px;text-align:right;\">").append(escape(percent(item.getActualChange())))
                        .append("</td>")
                        .append("<td style=\"padding:6px;text-align:right;")
                        .append(over ? "color:#c0392b;" : "").append("\">")
                        .append(escape(percent(item.getErrorValue()))).append("</td></tr>");
            }
            builder.append("</tbody></table>");
        }
        if (!safe(calibration.getGaps()).isEmpty()) {
            builder.append("<h3 style=\"font-size:15px;margin:16px 0 6px;color:#c0392b;\">未能校准</h3>")
                    .append("<ul style=\"font-size:13px;line-height:1.8;margin:0 0 8px;padding-left:18px;\">");
            for (CalibrationGapVO gap : safe(calibration.getGaps())) {
                builder.append("<li>").append(escape(gap.getVarietyCode())).append(" ")
                        .append(escape(text(gap.getVarietyName()))).append("：")
                        .append(escape(text(gap.getReason()))).append("</li>");
            }
            builder.append("</ul>");
        }
        if (calibration.getNotice() != null && !calibration.getNotice().isBlank()) {
            builder.append("<p style=\"font-size:12px;color:#8a919f;margin:0 0 8px;\">")
                    .append(escape(calibration.getNotice())).append("</p>");
        }
    }

    /**
     * 渲染「未配置持仓」提示邮件的 HTML
     *
     * @param content 邮件模型
     * @param builder 正文构建器
     */
    private void appendEmptyNotice(StringBuilder builder, MailContent content) {
        String title = content.getPoint() == null ? "收盘前提醒" : content.getPoint().getMailTitle();
        builder.append("<h2 style=\"font-size:18px;margin:0 0 8px;\">尚未录入持仓</h2>")
                .append("<p style=\"font-size:14px;line-height:1.7;margin:0 0 8px;\">")
                .append(escape(content.getTradeDate() + " 的" + title + "未发送，因为没有可提醒的持仓。"))
                .append("</p>")
                .append("<p style=\"font-size:14px;line-height:1.7;margin:0 0 8px;\">")
                .append("请先到页面录入持仓，录入后各时点会收到含预估涨跌与建议金额的邮件。")
                .append("</p>")
                .append("<p style=\"font-size:12px;color:#8a919f;margin:16px 0 0;\">")
                .append(escape(DISCLAIMER)).append("</p>");
    }

    /**
     * 渲染正文头部，含数据截止时间与误差说明
     *
     * @param builder 正文构建器
     * @param content 邮件模型
     */
    private void appendHeader(StringBuilder builder, MailContent content) {
        String title = content.getPoint() == null ? "收盘前提醒" : content.getPoint().getMailTitle();
        builder.append("<h2 style=\"font-size:18px;margin:0 0 8px;\">").append(escape(title)).append(" ")
                .append(escape(content.getTradeDate().toString())).append("</h2>")
                .append("<p style=\"font-size:13px;line-height:1.7;margin:0 0 4px;color:#40474f;\">")
                .append("数据截止：<strong>").append(escape(dataCutoff(content))).append("</strong>")
                .append("　行情日期：").append(escape(text(content.getQuoteDate())))
                .append("　股息率日期：").append(escape(text(content.getDividendDataDate())))
                .append("</p>")
                .append("<p style=\"font-size:13px;line-height:1.7;margin:0 0 12px;color:#c0392b;\">")
                .append(escape(DISCLAIMER)).append("。</p>");
    }

    /**
     * 渲染持仓预估表格，手机宽度下按两列压缩
     *
     * @param builder 正文构建器
     * @param content 邮件模型
     */
    private void appendEstimateTable(StringBuilder builder, MailContent content) {
        builder.append("<h3 style=\"font-size:15px;margin:12px 0 6px;\">持仓预估</h3>");
        if (content.getItems().isEmpty()) {
            builder.append("<p style=\"font-size:13px;color:#8a919f;margin:0 0 8px;\">")
                    .append(escape(text(content.getEstimateUnavailableReason())))
                    .append("</p>");
        } else {
            builder.append("<table style=\"width:100%;border-collapse:collapse;font-size:13px;\">")
                    .append("<thead><tr style=\"background:#f0f2f5;\">")
                    .append("<th style=\"text-align:left;padding:6px;\">基金</th>")
                    .append("<th style=\"text-align:left;padding:6px;\">类型 / 档位</th>")
                    .append("<th style=\"text-align:right;padding:6px;\">预估</th>")
                    .append("<th style=\"text-align:right;padding:6px;\">可信度</th>")
                    .append("</tr></thead><tbody>");
            for (MailContent.Item item : content.getItems()) {
                builder.append("<tr style=\"border-bottom:1px solid #eef0f3;\">")
                        .append("<td style=\"padding:6px;\">").append(escape(item.getCode()))
                        .append(" ").append(escape(text(item.getName()))).append("</td>")
                        .append("<td style=\"padding:6px;\">").append(escape(text(item.getCategory())))
                        .append(" / ").append(escape(text(item.getTier()))).append("</td>")
                        .append("<td style=\"padding:6px;text-align:right;\">").append(escape(changeText(item)))
                        .append("</td>")
                        .append("<td style=\"padding:6px;text-align:right;\">").append(escape(text(item.getConfidence())))
                        .append("</td></tr>");
            }
            builder.append("</tbody></table>");
        }
        if (content.getOverallChange() != null) {
            builder.append("<p style=\"font-size:13px;margin:8px 0 0;\">整体预估：<strong>")
                    .append(escape(percent(content.getOverallChange()))).append("</strong>")
                    .append(content.getOverallNote() == null ? "" : "（" + escape(content.getOverallNote()) + "）")
                    .append("</p>");
        }
    }

    /**
     * 渲染无法预估段，单独成段并说明原因，不与正常基金混排
     *
     * @param builder 正文构建器
     * @param content 邮件模型
     */
    private void appendUnavailableSection(StringBuilder builder, MailContent content) {
        builder.append("<h3 style=\"font-size:15px;margin:16px 0 6px;color:#c0392b;\">今日无法预估</h3>");
        if (content.getUnavailableItems().isEmpty()) {
            builder.append("<p style=\"font-size:13px;color:#8a919f;margin:0 0 8px;\">无</p>");
            return;
        }
        builder.append("<ul style=\"font-size:13px;line-height:1.8;margin:0 0 8px;padding-left:18px;\">");
        for (MailContent.Item item : content.getUnavailableItems()) {
            builder.append("<li>").append(escape(item.getCode())).append(" ")
                    .append(escape(text(item.getName()))).append("：")
                    .append(escape(text(item.getUnavailableReason()))).append("</li>");
        }
        builder.append("</ul>");
    }

    /**
     * 渲染红利建议段，参数不可用时明确说明不给动作
     *
     * @param builder 正文构建器
     * @param content 邮件模型
     */
    private void appendDividendSection(StringBuilder builder, MailContent content) {
        DividendAdvisoryVO advisory = content.getDividendAdvisory();
        if (advisory != null && advisory.getTotalAddAmount() != null && advisory.getTotalReduceAmount() != null) {
            builder.append("<p style=\"font-size:13px;margin:0 0 8px;\">买入合计 ")
                    .append(escape(money(advisory.getTotalAddAmount()))).append("　卖出合计 ")
                    .append(escape(money(advisory.getTotalReduceAmount()))).append("</p>");
        }
        builder.append("<h3 style=\"font-size:15px;margin:16px 0 6px;\">策略提醒</h3>");
        if (content.getDividendSummary().isEmpty()) {
            builder.append("<p style=\"font-size:13px;color:#8a919f;margin:0 0 8px;\">今日无红利持仓，暂无红利加减仓建议。</p>");
            return;
        }
        builder.append("<ul style=\"font-size:13px;line-height:1.8;margin:0 0 8px;padding-left:18px;\">");
        for (String summary : content.getDividendSummary()) {
            builder.append("<li>").append(escape(summary)).append("</li>");
        }
        builder.append("</ul>");
    }

    /**
     * 渲染网格提醒段，参数不可用或未触发时都明确说明，不留空段
     *
     * @param builder 正文构建器
     * @param content 邮件模型
     */
    private void appendGridSection(StringBuilder builder, MailContent content) {
        GridAdvisoryVO advisory = content.getGridAdvisory();
        if (advisory != null && advisory.getTotalBuyAmount() != null && advisory.getTotalSellAmount() != null) {
            builder.append("<p style=\"font-size:13px;margin:0 0 8px;\">网格买入合计 ")
                    .append(escape(money(advisory.getTotalBuyAmount()))).append("　卖出合计 ")
                    .append(escape(money(advisory.getTotalSellAmount()))).append("</p>");
        }
        builder.append("<h3 style=\"font-size:15px;margin:16px 0 6px;\">网格提醒</h3>");
        if (content.getGridSummary().isEmpty()) {
            builder.append("<p style=\"font-size:13px;color:#8a919f;margin:0 0 8px;\">")
                    .append("今日无场内 ETF 持仓，暂无网格提醒。</p>");
            return;
        }
        builder.append("<ul style=\"font-size:13px;line-height:1.8;margin:0 0 8px;padding-left:18px;\">");
        for (String summary : content.getGridSummary()) {
            builder.append("<li>").append(escape(summary)).append("</li>");
        }
        builder.append("</ul>");
        if (advisory != null && advisory.getDividendNote() != null) {
            builder.append("<p style=\"font-size:12px;color:#8a919f;margin:0 0 8px;\">")
                    .append(escape(advisory.getDividendNote())).append("</p>");
        }
    }

    /**
     * 渲染债券监控段，参数不可用与未触发都明确说明，不留空段
     *
     * @param builder 正文构建器
     * @param content 邮件模型
     */
    private void appendBondSection(StringBuilder builder, MailContent content) {
        builder.append("<h3 style=\"font-size:15px;margin:16px 0 6px;\">债券监控</h3>");
        if (content.getBondSummary().isEmpty()) {
            builder.append("<p style=\"font-size:13px;color:#8a919f;margin:0 0 8px;\">")
                    .append("今日无债券型持仓，暂无换仓提醒。</p>");
            return;
        }
        builder.append("<ul style=\"font-size:13px;line-height:1.8;margin:0 0 8px;padding-left:18px;\">");
        for (String summary : content.getBondSummary()) {
            builder.append("<li>").append(escape(summary)).append("</li>");
        }
        builder.append("</ul>");
        BondAdvisoryVO advisory = content.getBondAdvisory();
        if (advisory != null && advisory.getSidewaysDaysThreshold() != null) {
            builder.append("<p style=\"font-size:12px;color:#8a919f;margin:0 0 8px;\">判定阈值：横盘 ")
                    .append(advisory.getSidewaysDaysThreshold()).append(" 个交易日，年化斜率低于 ")
                    .append(escape(percent(advisory.getWeakSlopeThreshold()))).append("</p>");
        }
    }

    /**
     * 渲染技术指标段，只列触发的信号，参数摘要与之一并给出
     *
     * @param builder 正文构建器
     * @param content 邮件模型
     */
    private void appendIndicatorSection(StringBuilder builder, MailContent content) {
        builder.append("<h3 style=\"font-size:15px;margin:16px 0 6px;\">技术指标</h3>");
        if (content.getIndicatorSummary().isEmpty()) {
            builder.append("<p style=\"font-size:13px;color:#8a919f;margin:0 0 8px;\">")
                    .append("今日无触发信号，指标数值请到页面查看。</p>");
            return;
        }
        builder.append("<ul style=\"font-size:13px;line-height:1.8;margin:0 0 8px;padding-left:18px;\">");
        for (String summary : content.getIndicatorSummary()) {
            builder.append("<li>").append(escape(summary)).append("</li>");
        }
        builder.append("</ul>");
        IndicatorAdvisoryVO advisory = content.getIndicatorAdvisory();
        if (advisory != null && advisory.getParamSummary() != null) {
            builder.append("<p style=\"font-size:12px;color:#8a919f;margin:0 0 8px;\">本次参数：")
                    .append(escape(advisory.getParamSummary())).append("</p>");
        }
    }

    /**
     * 渲染历史教训警示段，每条都带可读的教训说明
     *
     * @param builder 正文构建器
     * @param content 邮件模型
     */
    private void appendLessonSection(StringBuilder builder, MailContent content) {
        builder.append("<h3 style=\"font-size:15px;margin:16px 0 6px;\">历史教训警示</h3>");
        if (content.getLessonSummary().isEmpty()) {
            builder.append("<p style=\"font-size:13px;color:#8a919f;margin:0 0 8px;\">")
                    .append("本次历史操作未命中追高、盲目换仓或恐慌卖出。</p>");
            return;
        }
        builder.append("<ul style=\"font-size:13px;line-height:1.8;margin:0 0 8px;padding-left:18px;\">");
        for (String summary : content.getLessonSummary()) {
            builder.append("<li>").append(escape(summary)).append("</li>");
        }
        builder.append("</ul>");
    }

    /**
     * 渲染页脚，把误差与执行口径再写一次
     *
     * @param builder 正文构建器
     * @param content 邮件模型
     */
    private void appendFooter(StringBuilder builder, MailContent content) {
        builder.append("<hr style=\"border:none;border-top:1px solid #eef0f3;margin:16px 0 8px;\">")
                .append("<p style=\"font-size:12px;color:#8a919f;line-height:1.7;margin:0;\">")
                .append(escape(DISCLAIMER)).append("；建议金额仅供参考，买卖仍由本人在支付宝或券商执行。")
                .append(" 数据截止：").append(escape(dataCutoff(content))).append("</p>");
    }

    /**
     * 取数据截止文字，缺失时退回交易日
     *
     * @param content 邮件模型
     * @return 截止文字
     */
    /**
     * 在 HTML 正文显示历史来源、缺失原因或盘后补算时间
     *
     * @param builder HTML 构造器
     * @param content 邮件模型
     */
    private void appendSourceNoticeHtml(StringBuilder builder, MailContent content) {
        String notice = content.getSourceNotice();
        if (notice == null || notice.isBlank()) {
            return;
        }
        builder.append("<p style=\"font-size:12px;line-height:1.7;color:#8a6d3b;background:#fff7e6;")
                .append("border:1px solid #ffe2b8;border-radius:6px;padding:8px 10px;margin:8px 0;\">")
                .append("数据来源：").append(escape(notice)).append("</p>");
    }

    private String dataCutoff(MailContent content) {
        if (content.getDataCutoffDate() != null) {
            return content.getDataCutoffDate().toString();
        }
        return content.getTradeDate() == null ? "—" : content.getTradeDate().toString();
    }

    /**
     * 拼单只基金的涨跌文字，B 档给区间、C 档给方向，绝不编数
     *
     * @param item 邮件行
     * @return 涨跌文字
     */
    private String changeText(MailContent.Item item) {
        if (item.getEstimatedChange() != null) {
            return percent(item.getEstimatedChange());
        }
        if (item.getIntervalLow() != null && item.getIntervalHigh() != null) {
            return "区间 " + percent(item.getIntervalLow()) + " ~ " + percent(item.getIntervalHigh());
        }
        if (item.getDirection() != null) {
            return "方向 " + item.getDirection();
        }
        return "—";
    }

    /**
     * 百分比格式化，带符号并保留两位
     *
     * @param value 百分点
     * @return 文本
     */
    private String percent(BigDecimal value) {
        if (value == null) {
            return "—";
        }
        BigDecimal scaled = value.setScale(2, RoundingMode.HALF_UP);
        return (scaled.signum() > 0 ? "+" : "") + scaled.toPlainString() + "%";
    }

    /**
     * 金额格式化，保留两位
     *
     * @param value 金额
     * @return 文本
     */
    private String money(BigDecimal value) {
        return value == null ? "—" : value.setScale(2, RoundingMode.HALF_UP).toPlainString() + " 元";
    }

    /**
     * 空值替换为横线，避免正文出现 null
     *
     * @param value 原文
     * @return 文本
     */
    private String text(Object value) {
        return value == null ? "—" : String.valueOf(value);
    }

    /**
     * 计数空值降级为 0，避免正文出现横线
     *
     * @param value 计数
     * @return 计数文本
     */
    private String num(Integer value) {
        return value == null ? "0" : String.valueOf(value);
    }

    /**
     * 空列表兜底，校准段与缺口段都可能为空
     *
     * @param list 原列表
     * @return 非空列表
     * @param <T>  元素类型
     */
    private <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }

    /**
     * HTML 转义，品种名里的特殊字符不能破坏排版
     *
     * @param value 原文
     * @return 转义后文本
     */
    private String escape(String value) {
        return EscapeUtil.escapeHtml4(value == null ? "" : value);
    }
}
