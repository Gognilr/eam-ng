package com.plant.eam.print.api;

import com.plant.eam.print.api.LabelPdfRenderer.Paper;
import com.plant.eam.print.api.LabelPdfRenderer.Template;
import java.util.List;
import java.util.UUID;

/** 按已发布模板提交同纸型标签，任务与文件沿用 P3 §5.6。 */
public interface LabelJobApi {
    PrintJobView createLabels(Template template, Paper paper, List<UUID> docIds);
}
