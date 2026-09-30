package com.plant.eam.print.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.config.api.ParamApi;
import com.plant.eam.print.api.PrintModelView;
import com.plant.eam.print.infra.OfflinePdfRenderer;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.*;

class AC_PRT_001_OfflinePdfTest {
    @Test
    @DisplayName("AC-PRT-001 真实 Chromium 离线生成 PDF，中文模型文字可提取、双页一致且不访问网络；不代表 App 联调")
    void realPdfIncludesChineseAndNeverLoadsNetwork() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        var server = new ServerSocket();
        server.bind(new InetSocketAddress("127.0.0.1", 0));
        Thread probe =
                new Thread(
                        () -> {
                            while (!server.isClosed()) {
                                try (var socket = server.accept()) {
                                    hits.incrementAndGet();
                                    socket.getOutputStream()
                                            .write(
                                                    "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"
                                                            .getBytes(
                                                                    java.nio.charset
                                                                            .StandardCharsets
                                                                            .US_ASCII));
                                } catch (java.io.IOException ex) {
                                    if (!server.isClosed())
                                        throw new java.io.UncheckedIOException(ex);
                                }
                            }
                        },
                        "controlled-print-network-probe");
        probe.setDaemon(true);
        probe.start();
        try {
            String html =
                    "<h1>机械密封 CONTROLLED-PRINT</h1><p>受控模型</p><img src=\"http://127.0.0.1:"
                            + server.getLocalPort()
                            + "/resource\"><script>fetch('/resource')</script>";
            var model =
                    new PrintModelView(
                            "CONTROLLED",
                            UUID.randomUUID(),
                            1,
                            "DEMO_REQ",
                            UUID.randomUUID(),
                            "A4",
                            "PORTRAIT",
                            "",
                            "h1 {color: black;}",
                            null,
                            html);
            var renderer =
                    new OfflinePdfRenderer(
                            new ParamApi() {
                                public String requiredValue(String code) {
                                    throw new AssertionError(code);
                                }

                                public int requiredInteger(String code) {
                                    return switch (code) {
                                        case "print.pdf.timeout-seconds" -> 30;
                                        case "print.pdf.max-batch-size" -> 100;
                                        default -> throw new AssertionError(code);
                                    };
                                }
                            });
            byte[] bytes = renderer.render(List.of(model, model));
            assertThat(bytes)
                    .startsWith("%PDF-".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            try (var document = Loader.loadPDF(bytes)) {
                assertThat(document.getNumberOfPages()).isEqualTo(2);
                String text = new PDFTextStripper().getText(document);
                assertThat(text.split("CONTROLLED-PRINT", -1)).hasSize(3);
                assertThat(text).contains("机械密封", "受控模型");
            }
            assertThat(hits).hasValue(0);
        } finally {
            server.close();
            probe.join();
        }
    }
}
