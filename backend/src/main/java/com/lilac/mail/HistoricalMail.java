package com.lilac.mail;

import com.lilac.domain.dto.estimate.CalibrationRequest;
import com.lilac.domain.vo.CalibrationResultVO;
import com.lilac.domain.vo.EstimateFormalBatchVO;
import com.lilac.domain.vo.MailPreviewVO;
import com.lilac.enums.SendPoint;
import com.lilac.service.EstimateCalibrationService;
import com.lilac.service.EstimateFormalBatchService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * 为历史预览与投递提供同一份按日期和时点还原的正文
 */
@Component
@RequiredArgsConstructor
public class HistoricalMail {

    private final MailArchive archive;
    private final EstimateFormalBatchService formalBatchService;
    private final EstimateCalibrationService calibrationService;
    private final MailContentBuilder contentBuilder;
    private final MailRenderer renderer;

    /**
     * 优先使用当时的归档，归档缺失时按固定留存还原并标明缺口
     */
    public MailPreviewVO resolve(SendPoint point, LocalDate date) {
        EstimateFormalBatchVO batch = point == SendPoint.PRE_CLOSE ? formalBatchService.find(date) : null;
        MailArchive.Archived archived = batch == null ? archive.readLatest(date, point)
                : archive.readBound(date, point, batch.getContentPath());
        MailPreviewVO vo = new MailPreviewVO();
        if (archived != null) {
            vo.setSubject(archived.getSubject() == null ? point.getMailTitle() + "（历史归档）" : archived.getSubject());
            vo.setText(archived.getText());
            vo.setHtml(archived.getHtml());
            return vo;
        }
        CalibrationResultVO calibration = null;
        if (point == SendPoint.EVENING) {
            CalibrationRequest request = new CalibrationRequest();
            request.setTradeDate(date);
            request.setPreviewOnly(Boolean.TRUE);
            calibration = calibrationService.calibrate(request);
        }
        MailContent content = contentBuilder.buildHistorical(point, date, batch, calibration);
        vo.setSubject(renderer.subject(content, false));
        vo.setText(renderer.text(content));
        vo.setHtml(renderer.html(content));
        return vo;
    }
}
