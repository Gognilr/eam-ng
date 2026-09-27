package com.plant.eam.approval.app;

import com.plant.eam.approval.infra.engine.ApprovalEnginePort;
import com.plant.eam.approval.infra.engine.EngineDefinitionRef;
import com.plant.eam.common.Ids;
import java.io.InputStream;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile({"dev", "test"})
class DemoApprovalFlowSeedRunner implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ApprovalEnginePort enginePort;
    private final Ids ids;
    private final Clock clock;

    DemoApprovalFlowSeedRunner(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            ApprovalEnginePort enginePort,
            Ids ids,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.enginePort = enginePort;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws Exception {
        ClassPathResource resource =
                new ClassPathResource("db/seed/default/approval/flows/DEMO_SINGLE_APPROVAL.json");
        try (InputStream input = resource.getInputStream()) {
            for (JsonNode item : objectMapper.readTree(input)) {
                seed(item);
            }
        }
    }

    private void seed(JsonNode item) {
        JsonNode content = item.path("content");
        String flowCode = content.path("flowCode").asString();
        if (jdbcTemplate.queryForObject(
                        "select count(*) from wf.apv_flow where flow_code = ?",
                        Integer.class,
                        flowCode)
                > 0) {
            return;
        }
        EngineDefinitionRef definition =
                enginePort.deployOneNodeFlow(
                        flowCode,
                        item.path("name").asString(),
                        content.path("version").asInt(),
                        content.path("nodeCode").asString(),
                        content.path("nodeName").asString());
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into wf.apv_flow (id, created_at, updated_at, version, flow_code, name, doc_type, gate_code, engine_def_id, engine_def_version, description, enabled) values (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, true) on conflict (flow_code) do nothing",
                ids.newId(),
                now,
                now,
                flowCode,
                item.path("name").asString(),
                content.path("docType").asString(),
                content.path("gateCode").asString(),
                definition.id(),
                definition.version(),
                "P5 行走骨架示例流程；审批人按 FIELD 策略解析");
    }
}
