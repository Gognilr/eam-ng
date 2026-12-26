package com.plant.eam.print.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.print.api.LabelFields;
import com.plant.eam.print.api.LabelPdfRenderer;
import com.plant.eam.print.domain.PrintErrors;
import com.plant.eam.print.infra.OfflinePdfRenderer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** 仅允许随包标签模板，二维码与纸面共用同一编码，调用方不能传入任意载荷。 */
@Component
public class TemplateLabelPdfRenderer implements LabelPdfRenderer, LabelFields {
    private final PrintTemplateEngine templates;
    private final OfflinePdfRenderer pdf;

    public TemplateLabelPdfRenderer(PrintTemplateEngine templates, OfflinePdfRenderer pdf) {
        this.templates = templates;
        this.pdf = pdf;
    }

    @Override
    public byte[] render(Template template, Paper paper, List<Label> labels) {
        if (template == null || paper == null || labels == null)
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        var codes = new HashSet<String>();
        for (var label : labels) {
            if (label == null || !codes.add(label.code()))
                throw new BizException(PrintErrors.INVALID_TEMPLATE);
        }
        String html = resource(template.name() + "/template.hbs");
        String css = resource("label.css");
        try {
            return pdf.renderLabels(
                    paper,
                    css,
                    labels,
                    label -> templates.render(html, css, model(template, label)));
        } catch (IllegalArgumentException ex) {
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        }
    }

    @Override
    public Map<String, Object> model(Template template, Label label) {
        if (template == null
                || label == null
                || label.code() == null
                || label.name() == null
                || label.name().isBlank()
                || label.name().length() > 100 // hardcode-ok: B01 设备、位置名称列长
                || label.name().codePoints().anyMatch(Character::isISOControl)
                || (label.tagNo() != null && !label.tagNo().matches("[A-Z0-9-]{1,50}")))
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        // 主数据标准 §3.5、Q-671：只编码标识，不接受位号、网址或任意二维码正文。
        String code = label.code();
        String payload =
                switch (template) {
                    case EQUIP_LABEL -> {
                        if (!code.matches("EQ[0-9]{7}"))
                            throw new BizException(PrintErrors.INVALID_TEMPLATE);
                        yield "EAM1:EQ:" + code;
                    }
                    case LOC_LABEL -> {
                        if (!code.matches("[A-Za-z0-9._-]{1,20}"))
                            throw new BizException(PrintErrors.INVALID_TEMPLATE);
                        yield "EAM1:LOC:" + code;
                    }
                };
        return Map.of(
                "code",
                code,
                "name",
                label.name(),
                "tag",
                label.tagNo() == null ? "" : label.tagNo(),
                "payload",
                payload,
                "nameLength",
                label.name().length(),
                "tagLength",
                label.tagNo() == null ? 0 : label.tagNo().length());
    }

    private static String resource(String name) {
        try {
            return new ClassPathResource("print-templates/" + name)
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new BizException(PrintErrors.PDF_UNAVAILABLE);
        }
    }
}
