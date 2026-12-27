package com.lilac.mail;

import com.lilac.domain.dto.estimate.CalibrationRequest;
import com.lilac.domain.vo.EstimateFormalBatchVO;
import com.lilac.enums.SendPoint;
import com.lilac.service.EstimateCalibrationService;
import com.lilac.service.EstimateFormalBatchService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 验证历史正文的归档优先和只读降级处理
 */
class HistoricalMailTest {

    private static final LocalDate DATE = LocalDate.of(2026, 10, 28);
    private final MailArchive archive = mock(MailArchive.class);
    private final EstimateFormalBatchService formal = mock(EstimateFormalBatchService.class);
    private final EstimateCalibrationService calibration = mock(EstimateCalibrationService.class);
    private final MailContentBuilder builder = mock(MailContentBuilder.class);
    private final HistoricalMail historical = new HistoricalMail(archive, formal, calibration, builder, new MailRenderer());

    /**
     * 命中正式批次对应的归档时直接读取原文
     */
    @Test
    void usesArchiveBoundToFormalBatch() {
        EstimateFormalBatchVO batch = new EstimateFormalBatchVO();
        batch.setContentPath("mail/formal.txt");
        when(formal.find(DATE)).thenReturn(batch);
        MailArchive.Archived archived = new MailArchive.Archived();
        archived.setSubject("原主题");
        archived.setText("原正文");
        archived.setHtml("<p>原正文</p>");
        when(archive.readBound(DATE, SendPoint.PRE_CLOSE, batch.getContentPath())).thenReturn(archived);

        var body = historical.resolve(SendPoint.PRE_CLOSE, DATE);

        assertThat(body.getText()).isEqualTo("原正文");
        assertThat(body.getHtml()).isEqualTo("<p>原正文</p>");
        verifyNoInteractions(builder, calibration);
    }

    /**
     * 正式归档缺失时只按固定批次还原
     */
    @Test
    void usesFixedBatchWhenBoundArchiveIsMissing() {
        EstimateFormalBatchVO batch = new EstimateFormalBatchVO();
        when(formal.find(DATE)).thenReturn(batch);
        MailContent content = new MailContent();
        content.setPoint(SendPoint.PRE_CLOSE);
        content.setTradeDate(DATE);
        content.setSourceNotice("原策略正文缺失，按固定批次恢复");
        when(builder.buildHistorical(SendPoint.PRE_CLOSE, DATE, batch, null)).thenReturn(content);

        var body = historical.resolve(SendPoint.PRE_CLOSE, DATE);

        assertThat(body.getText()).contains("按固定批次恢复");
        assertThat(body.getHtml()).contains("按固定批次恢复");
        verifyNoInteractions(calibration);
    }

    /**
     * 晚间归档缺失时使用指定日期并标记校准为只读预览
     */
    @Test
    void eveningFallbackUsesReadOnlyCalibration() {
        MailContent content = new MailContent();
        content.setPoint(SendPoint.EVENING);
        content.setTradeDate(DATE);
        when(builder.buildHistorical(eq(SendPoint.EVENING), eq(DATE), isNull(), any())).thenReturn(content);

        historical.resolve(SendPoint.EVENING, DATE);

        ArgumentCaptor<CalibrationRequest> request = ArgumentCaptor.forClass(CalibrationRequest.class);
        verify(calibration).calibrate(request.capture());
        assertThat(request.getValue().getTradeDate()).isEqualTo(DATE);
        assertThat(request.getValue().getPreviewOnly()).isTrue();
        verifyNoInteractions(formal);
    }
}
