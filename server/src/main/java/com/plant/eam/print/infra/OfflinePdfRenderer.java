package com.plant.eam.print.infra;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.print.api.LabelFields;
import com.plant.eam.print.api.LabelPdfRenderer.Label;
import com.plant.eam.print.api.LabelPdfRenderer.Paper;
import com.plant.eam.print.api.PrintModelView;
import com.plant.eam.print.domain.PrintErrors;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Function;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** 仅接收服务生成的票面模型；不暴露用户 HTML、文件路径或浏览器启动参数。 */
@Component
public class OfflinePdfRenderer {
    private final ParamApi parameters;

    public OfflinePdfRenderer(ParamApi parameters) {
        this.parameters = parameters;
    }

    private int batchTimeout(int count) {
        int limit = parameters.requiredInteger("print.pdf.max-batch-size");
        int seconds = parameters.requiredInteger("print.pdf.timeout-seconds");
        if (limit <= 0 || seconds <= 0 || count == 0 || count > limit)
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        return seconds;
    }

    public byte[] render(List<PrintModelView> models) {
        int seconds = batchTimeout(models.size());
        PrintModelView first = models.getFirst();
        if (models.stream()
                .anyMatch(
                        model ->
                                !model.templateCode().equals(first.templateCode())
                                        || !model.versionId().equals(first.versionId())
                                        || !model.paper().equals(first.paper())
                                        || !model.orientation().equals(first.orientation())))
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        String size =
                switch (first.paper()) {
                    case "A4", "A3", "A5" -> first.paper();
                    case "LABEL_60X40", "LABEL_100X70" -> labelSize(Paper.valueOf(first.paper()));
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
        StringBuilder body = new StringBuilder();
        for (PrintModelView model : models)
            body.append("<section class=\"print-sheet\">")
                    .append(model.html())
                    .append("</section>");
        if (LabelFields.isLabel(first.templateCode()))
            return labelPdf(Paper.valueOf(first.paper()), size, first.css(), body, seconds);
        String css =
                "body{font-family:EamChinese,EamLatin,sans-serif;font-size:12px;} "
                        + "table{border-collapse:collapse;} th,td{padding:4px;} "
                        + ".print-page-break{break-after:page;} "
                        + ".print-sheet:not(:last-child){break-after:page;}"
                        + first.css();
        return execute(document(size, "10mm", css, body.toString()), seconds);
    }

    private static String labelSize(Paper paper) {
        return switch (paper) {
            case LABEL_60X40 -> "60mm 40mm";
            case LABEL_100X70 -> "100mm 70mm";
        };
    }

    /** 标签模板自带安全留边，不套用普通单据的 10 mm 页边距。先核资源上限再生成二维码。 */
    public byte[] renderLabels(
            Paper paper, String css, List<Label> labels, Function<Label, String> render) {
        int seconds = batchTimeout(labels.size());
        StringBuilder body = new StringBuilder();
        for (Label label : labels) {
            body.append("<section class=\"print-sheet\">")
                    .append(render.apply(label))
                    .append("</section>");
        }
        return labelPdf(paper, labelSize(paper), css, body, seconds);
    }

    private byte[] labelPdf(Paper paper, String size, String css, StringBuilder body, int seconds) {
        String scale = paper == Paper.LABEL_60X40 ? "1mm" : "1.666mm";
        String style =
                "body{font-size:"
                        + scale
                        + ";}.print-sheet:not(:last-child){break-after:page;}"
                        + css;
        return execute(document(size, "0", style, body.toString()), seconds);
    }

    /** 一次性个人二维码卡片渲染；不接受任意纸张、模板或批量任务。 */
    public byte[] renderTransientQrCard(String cardHtml, String cardCss) {
        int seconds = parameters.requiredInteger("print.pdf.timeout-seconds");
        if (seconds <= 0 || cardHtml == null || cardCss == null)
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        String css =
                "html,body{width:85.6mm;height:54mm;margin:0;padding:0;overflow:hidden;} "
                        + "body{font-family:EamChinese,EamLatin,sans-serif;font-size:12px;} "
                        + cardCss;
        return execute(document("85.6mm 54mm", "0", css, cardHtml), seconds);
    }

    private String document(String size, String margin, String css, String body) {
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
                .append(";margin:")
                .append(margin)
                .append(";} ")
                .append(css)
                .append("</style></head><body>")
                .append(body)
                .append("</body></html>");
        return html.toString();
    }

    private byte[] execute(String html, int seconds) {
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
                .execute(command, html.getBytes(java.nio.charset.StandardCharsets.UTF_8), seconds);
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
