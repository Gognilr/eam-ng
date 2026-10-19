package com.plant.eam.asset.api;

import com.plant.eam.attr.api.TemplateVersionRef;

/** 分类绑定动作的当前分类与独立模板版本。 */
public record ClassificationTemplateBindingResult(
        ClassificationRef classification, TemplateVersionRef template) {}
