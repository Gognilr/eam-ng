package com.plant.eam.config.api;

/** 按配置编码读取系统参数，不在调用方复制默认值。 */
public interface ParamApi {
    String requiredValue(String code);

    int requiredInteger(String code);
}
