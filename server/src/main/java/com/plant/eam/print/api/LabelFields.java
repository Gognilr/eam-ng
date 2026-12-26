package com.plant.eam.print.api;

import com.plant.eam.print.api.LabelPdfRenderer.Label;
import com.plant.eam.print.api.LabelPdfRenderer.Template;
import java.util.Map;

/** 随包样稿和已发布标签共用同一套字段校验及二维码内容。 */
public interface LabelFields {
    static boolean isLabel(String code) {
        return Template.EQUIP_LABEL.name().equals(code) || Template.LOC_LABEL.name().equals(code);
    }

    Map<String, Object> model(Template template, Label label);
}
