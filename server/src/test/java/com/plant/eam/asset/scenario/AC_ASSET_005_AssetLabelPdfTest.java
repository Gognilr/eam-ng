package com.plant.eam.asset.scenario;

import static com.plant.eam.print.api.LabelPdfRenderer.Paper.*;
import static org.assertj.core.api.Assertions.*;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.plant.eam.asset.api.EquipmentRef;
import com.plant.eam.asset.api.LocationRef;
import com.plant.eam.asset.app.AssetLabelPdf;
import com.plant.eam.asset.app.AssetScanService;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.support.MockMvcTestConfiguration;
import com.plant.eam.support.NoTestUsersConfiguration;
import com.plant.eam.support.PostgresTestSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@Import({NoTestUsersConfiguration.class, MockMvcTestConfiguration.class})
@DisplayName("AC-ASSET-005 从虚构设备与位置标签的实际 PDF 反扫双码")
class AC_ASSET_005_AssetLabelPdfTest extends PostgresTestSupport {
    @Autowired private AssetLabelPdf labels;
    @Autowired private ParamApi parameters;
    @TempDir Path directory;

    @Test
    @DisplayName("AC-ASSET-005 实物永久编码按选取顺序逐页可扫，未安装不带旧位号，长名称和位号不截断")
    void equipment() throws Exception {
        String longName = "虚构循环冷却水输送泵".repeat(10);
        String tag = "P-".repeat(24) + "01";
        var bytes =
                labels.equipment(
                        LABEL_60X40,
                        List.of(
                                equipment("EQ9000023", "虚构循环水泵", "P-701", true),
                                equipment("EQ9000001", "虚构备用泵<A&B>", "OLD-009", false),
                                equipment("EQ9000020", longName, tag, true)));
        verify(
                "EQUIP_LABEL",
                bytes,
                60,
                40,
                new Expected("EAM1:EQ:EQ9000023", "设备本体EQ9000023打印时位号P-701虚构循环水泵"),
                new Expected("EAM1:EQ:EQ9000001", "设备本体EQ9000001虚构备用泵<A&B>"),
                new Expected("EAM1:EQ:EQ9000020", "设备本体EQ9000020打印时位号" + tag + longName));
    }

    @Test
    @DisplayName("AC-ASSET-005 位置牌仅编码内部编号，大小写和标点保真，无位号的节点不虚构位号")
    void locations() throws Exception {
        var bytes =
                labels.locations(
                        LABEL_100X70,
                        List.of(
                                location("Demo_Loc.01-12345678", "虚构循环泵东侧机位", "P-701"),
                                location("B", "虚构试验区", null)));
        verify(
                "LOC_LABEL",
                bytes,
                100,
                70,
                new Expected(
                        "EAM1:LOC:Demo_Loc.01-12345678", "位置码Demo_Loc.01-12345678位号P-701虚构循环泵东侧机位"),
                new Expected("EAM1:LOC:B", "位置码B虚构试验区"));
    }

    @Test
    @DisplayName("AC-ASSET-005 空值、重复、畸形码或异常末页拒绝整批，不用位号补内部编码")
    void invalidBatch() {
        var first = equipment("EQ9000001", "虚构备用泵", null, false);
        reject(() -> labels.equipment(LABEL_60X40, null));
        reject(() -> labels.equipment(null, List.of(first)));
        reject(() -> labels.locations(LABEL_100X70, List.of()));
        reject(() -> labels.equipment(LABEL_60X40, Arrays.asList(first, null)));
        reject(() -> labels.equipment(LABEL_60X40, List.of(first, first)));
        reject(
                () ->
                        labels.equipment(
                                LABEL_60X40,
                                List.of(first, equipment(first.equipCode(), "另一件", null, false))));
        int limit = parameters.requiredInteger("print.pdf.max-batch-size");
        var tooMany =
                IntStream.rangeClosed(0, limit)
                        .mapToObj(i -> location("L" + i, "虚构位置", null))
                        .toList();
        reject(() -> labels.locations(LABEL_60X40, tooMany));
        for (String code :
                Arrays.asList(
                        null, "", "EQ000123", "eq0001234", " EQ0001234", "EQ0001234\n", "P-701")) {
            reject(
                    () ->
                            labels.equipment(
                                    LABEL_60X40,
                                    List.of(first, equipment(code, "虚构", null, false))));
        }
        for (String code :
                Arrays.asList(null, "", " ", "A".repeat(21), "含中文", "X:Y", "A/B", "https://a")) {
            reject(() -> labels.locations(LABEL_60X40, List.of(location(code, "虚构", "P-701"))));
        }
        for (String name : Arrays.asList(null, "　", "泵".repeat(101), "泵\n机")) {
            reject(() -> labels.locations(LABEL_60X40, List.of(location("L", name, "P-701"))));
        }
        reject(() -> labels.locations(LABEL_60X40, List.of(location("L", "虚构", "P".repeat(51)))));
    }

    private static void reject(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.code()).isIn("COMMON-400", "PRT-002"));
    }

    private record Expected(String payload, String text) {}

    private void verify(String template, byte[] bytes, int width, int height, Expected... pages)
            throws Exception {
        var file = Files.write(directory.resolve(template + ".pdf"), bytes);
        try (var pdf = Loader.loadPDF(file.toFile())) {
            assertThat(pdf.getNumberOfPages()).isEqualTo(pages.length);
            var renderer = new PDFRenderer(pdf);
            for (int i = 0; i < pages.length; i++) {
                var box = pdf.getPage(i).getMediaBox();
                assertThat(box.getWidth() * 25.4 / 72).isCloseTo(width, within(0.5));
                assertThat(box.getHeight() * 25.4 / 72).isCloseTo(height, within(0.5));
                var stripper = new PDFTextStripper();
                stripper.setStartPage(i + 1);
                stripper.setEndPage(i + 1);
                assertThat(stripper.getText(pdf).replaceAll("\\s", "")).isEqualTo(pages[i].text());
                var image = renderer.renderImageWithDPI(i, 300);
                int w = image.getWidth(), h = image.getHeight();
                var source = new RGBLuminanceSource(w, h, image.getRGB(0, 0, w, h, null, 0, w));
                String decoded =
                        new QRCodeReader()
                                .decode(new BinaryBitmap(new HybridBinarizer(source)))
                                .getText();
                assertThat(decoded).matches(AssetScanService.CONTENT).isEqualTo(pages[i].payload());
                for (int y = 0; y < h; y++)
                    for (int x = 0; x < w; x++) {
                        if (image.getRGB(x, y) != -1
                                && (x < 10 || y < 10 || x >= w - 10 || y >= h - 10))
                            fail("第 " + (i + 1) + " 页墨迹过于靠近纸边");
                    }
            }
        }
    }

    private static EquipmentRef equipment(String code, String name, String tag, boolean installed) {
        return new EquipmentRef(
                UUID.randomUUID(),
                code,
                name,
                tag,
                installed ? UUID.randomUUID() : null,
                null,
                "PRIVATE",
                "PRIVATE",
                null,
                null,
                null,
                null,
                null,
                false,
                false,
                1,
                List.of());
    }

    private static LocationRef location(String code, String name, String tag) {
        return new LocationRef(
                UUID.randomUUID(),
                null,
                tag == null ? "UNIT" : "TAG",
                code,
                tag,
                name,
                "PRIVATE",
                1,
                null,
                null,
                null,
                "ACTIVE",
                null,
                1,
                null,
                null,
                null,
                false,
                null,
                null,
                "PRIVATE",
                0,
                List.of());
    }
}
