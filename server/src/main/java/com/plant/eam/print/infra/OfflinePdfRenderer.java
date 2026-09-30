package com.plant.eam.print.infra;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.print.api.PrintModelView;
import com.plant.eam.print.domain.PrintErrors;
import java.io.IOException;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** 仅接收服务生成的票面模型；不暴露用户 HTML、文件路径或浏览器启动参数。 */
@Component
public class OfflinePdfRenderer {
    private final ParamApi parameters;

    public OfflinePdfRenderer(ParamApi parameters) {
        this.parameters = parameters;
    }

    public byte[] render(List<PrintModelView> models) {
        int limit = parameters.requiredInteger("print.pdf.max-batch-size");
        int seconds = parameters.requiredInteger("print.pdf.timeout-seconds");
        if (limit <= 0 || seconds <= 0 || models.isEmpty() || models.size() > limit)
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        PrintModelView first = models.getFirst();
        if (models.stream()
                .anyMatch(
                        m ->
                                !m.templateCode().equals(first.templateCode())
                                        || !m.versionId().equals(first.versionId())
                                        || !m.paper().equals(first.paper())
                                        || !m.orientation().equals(first.orientation())))
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        String size =
                switch (first.paper()) {
                    case "A4", "A3", "A5" -> first.paper();
                    case "LABEL_60X40" -> "60mm 40mm";
                    case "LABEL_100X70" -> "100mm 70mm";
                    default -> throw new BizException(PrintErrors.INVALID_TEMPLATE);
                };
        if (first.orientation().equals("LANDSCAPE")) {
            size =
                    switch (first.paper()) {
                        case "LABEL_60X40" -> "40mm 60mm";
                        case "LABEL_100X70" -> "70mm 100mm";
                        default -> size + " landscape";
                    };
        } else if (!first.orientation().equals("PORTRAIT"))
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        StringBuilder html =
                new StringBuilder("<!doctype html><html><head><meta charset=\"utf-8\"><style>");
        try {
            html.append(font("EamChinese", "noto-sans-sc-chinese-simplified-400-normal.woff2"));
            html.append(font("EamLatin", "noto-sans-sc-latin-400-normal.woff2"));
        } catch (IOException ex) {
            throw new BizException(PrintErrors.PDF_UNAVAILABLE);
        }
        html.append("@page {size: ")
                .append(size)
                .append(
                        ";margin: 10mm;} body{font-family:EamChinese,EamLatin,sans-serif;font-size:12px;} table{border-collapse:collapse;} th,td{padding:4px;} .print-page-break{break-after:page;} .print-sheet:not(:last-child){break-after:page;}")
                .append(first.css())
                .append("</style></head><body>");
        for (var model : models)
            html.append("<section class=\"print-sheet\">")
                    .append(model.html())
                    .append("</section>");
        html.append("</body></html>");
        var command = new ArrayList<String>();
        command.add(
                java.nio.file.Path.of(
                                System.getProperty("java.home"),
                                "bin",
                                System.getProperty("os.name").startsWith("Windows")
                                        ? "java.exe"
                                        : "java")
                        .toString());
        try {
            Class.forName("org.springframework.boot.loader.launch.PropertiesLauncher");
            command.add("-Dloader.main=" + PdfRenderWorker.class.getName());
            command.add("-cp");
            command.add(System.getProperty("java.class.path"));
            command.add("org.springframework.boot.loader.launch.PropertiesLauncher");
        } catch (ClassNotFoundException ex) {
            command.add("-cp");
            command.add(System.getProperty("java.class.path"));
            command.add(PdfRenderWorker.class.getName());
        }
        command.add(Integer.toString(seconds));
        return new PdfProcessRunner()
                .execute(
                        command,
                        html.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        seconds);
    }

    private String font(String family, String name) throws IOException {
        try (var input = new ClassPathResource("print/fonts/" + name).getInputStream()) {
            return "@font-face{font-family:"
                    + family
                    + ";font-weight:400;src:url(data:font/woff2;base64,"
                    + Base64.getEncoder().encodeToString(input.readAllBytes())
                    + ") format('woff2');}";
        }
    }
}
