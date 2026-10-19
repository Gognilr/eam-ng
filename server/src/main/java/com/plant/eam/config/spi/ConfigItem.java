package com.plant.eam.config.spi;

import java.util.Map;

/** 配置包中的自然键和管理接口内容。 */
public record ConfigItem(String code, String name, Map<String, Object> content, String source) {}
