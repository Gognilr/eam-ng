package com.plant.eam.knowledge.domain;

import java.util.UUID;

public final class DrawingPolicy {
    private DrawingPolicy() {}

    public static boolean visible(String status, boolean history, boolean editing) {
        return "EFFECTIVE".equals(status) || history && "SUPERSEDED".equals(status) || editing;
    }

    public static String preview(UUID pdf) {
        return pdf == null ? "请上传 PDF 版本" : "人工上传 PDF，未验证图内定位";
    }
}
