package com.plant.eam.print.api;

import java.util.List;

/** B01 §3.6、P3 §5。只生成内存 PDF，调用方按模板选择已授权的同类快照。 */
public interface LabelPdfRenderer {
    enum Paper {
        LABEL_60X40,
        LABEL_100X70
    }

    enum Template {
        EQUIP_LABEL,
        LOC_LABEL
    }

    record Label(String code, String name, String tagNo) {}

    byte[] render(Template template, Paper paper, List<Label> labels);
}
