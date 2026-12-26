package com.plant.eam.print.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.spi.QrCardPdfRenderer.QrCard;
import com.plant.eam.print.app.PrintQrCardPdfRenderer;
import com.plant.eam.print.app.PrintTemplateEngine;
import com.plant.eam.print.infra.OfflinePdfRenderer;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AC_IAM_002_QrCardRenderingTest {
    @ParameterizedTest(name = "虚构卡片 {index}")
    @ValueSource(ints = {42, 59, 113, 204})
    @DisplayName("AC-IAM-002 中文个人卡片在 300 dpi 整页反扫时能读回完整载荷")
    void scanWholeCard(int seed) throws Exception {
        // Q-680：固定复现旧版面误定位的码图。仅生成虚构样本，不签发账号凭据。
        var random = new Random(seed);
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String suffix = HexFormat.of().toHexDigits(random.nextLong()).substring(0, 12);
        var card =
                new QrCard(
                        "EAM1:USR:" + HexFormat.of().formatHex(bytes),
                        "测试人员target" + suffix,
                        "EMP_QR_target_" + suffix);
        ParamApi parameters = mock(ParamApi.class);
        when(parameters.requiredInteger("print.pdf.timeout-seconds")).thenReturn(30);
        var renderer =
                new PrintQrCardPdfRenderer(
                        new PrintTemplateEngine(), new OfflinePdfRenderer(parameters));

        try (var document = Loader.loadPDF(renderer.render(card))) {
            assertEquals(1, document.getNumberOfPages());
            var box = document.getPage(0).getMediaBox();
            assertTrue(Math.abs(box.getWidth() - 85.6 * 72 / 25.4) < 0.5);
            assertTrue(Math.abs(box.getHeight() - 54.0 * 72 / 25.4) < 0.5);
            String text = new PDFTextStripper().getText(document).replaceAll("\\s+", "");
            assertTrue(text.contains(card.name()) && text.contains(card.employeeNo()));
            assertFalse(text.contains(card.payload()));

            var image = new PDFRenderer(document).renderImageWithDPI(0, 300);
            int width = image.getWidth();
            int height = image.getHeight();
            int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
            var source = new RGBLuminanceSource(width, height, pixels);
            var bitmap = new BinaryBitmap(new HybridBinarizer(source));
            Map<DecodeHintType, Object> hints =
                    Map.of(
                            DecodeHintType.POSSIBLE_FORMATS,
                            List.of(BarcodeFormat.QR_CODE),
                            DecodeHintType.TRY_HARDER,
                            Boolean.TRUE);
            var result = new MultiFormatReader().decode(bitmap, hints);
            // 断言失败也不输出原文或识别值。
            assertTrue(card.payload().equals(result.getText()), "整页反扫结果与输入不一致");
        }
    }
}
