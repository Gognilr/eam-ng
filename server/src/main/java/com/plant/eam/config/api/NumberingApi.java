package com.plant.eam.config.api;

import java.util.Map;

/** 编码规则取号接口；调用方传入已从本模块数据读取的字段、组织简码上下文。 */
public interface NumberingApi {
    String next(String ruleCode, Map<String, Object> context);

    String preview(String ruleCode, Map<String, Object> context);
}
