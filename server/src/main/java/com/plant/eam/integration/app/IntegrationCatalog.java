package com.plant.eam.integration.app;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
class IntegrationCatalog {

    private final Map<String, IntegrationDefinition> definitions =
            Map.of(
                    "U8",
                    new IntegrationDefinition("U8", "用友 U8 只读", "spare", Set.of()),
                    "ACCESS_CONTROL",
                    new IntegrationDefinition(
                            "ACCESS_CONTROL",
                            "门禁（大华 ICC）",
                            "contractor",
                            Set.of("NONE", "FILE", "ICC_API")),
                    "VIDEO",
                    new IntegrationDefinition("VIDEO", "视频（大华 ICC）", "contractor", Set.of()),
                    "DINGTALK",
                    new IntegrationDefinition("DINGTALK", "钉钉工作通知", "notify", Set.of()));

    List<IntegrationDefinition> all() {
        return List.copyOf(definitions.values());
    }

    IntegrationDefinition find(String code) {
        return definitions.get(code);
    }
}
