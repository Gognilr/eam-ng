package com.plant.eam.print.spi;

import com.plant.eam.print.api.LabelPdfRenderer.Template;
import java.util.UUID;

/** P3 §5.2。仅为指定标签模板提供数据，每次读取均复核制签权及原对象读取权。 */
public interface LabelDataProvider extends PrintDataProvider {
    Template template();

    /** 通用入口查对象之前先校验功能权限，未授权者不能按响应区分编号是否存在。 */
    void requirePermission(UUID actor);
}
