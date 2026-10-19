package com.plant.eam.attr.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.attr.spi.AttrMigrationProvider;
import com.plant.eam.attr.spi.MigrationExample;
import com.plant.eam.attr.spi.MigrationImpact;
import com.plant.eam.attr.spi.MigrationPlan;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-ATTR-006 字段迁移通过归属模块 SPI 原子执行")
@Import(AC_ATTR_006_TemplateMigrationTest.MigrationProviderConfiguration.class)
class AC_ATTR_006_TemplateMigrationTest extends DemoScenarioSupport {

    private static final String TARGET_REF = "AC_ATTR_MIGRATION";

    @Autowired private ScenarioMigrationProvider migrationProvider;

    // Q-523：本类仍只验受控SPI，用不匹配targetKind的mock替换真实生产提供方，原业务断言保持。
    @MockitoBean(name = "equipmentAttributeMigrationProvider")
    private AttrMigrationProvider isolatedProductionProvider;

    @Test
    @WithMockUser(authorities = {"sys:attr:view", "sys:attr:edit", "sys:attr:publish"})
    void migrationPreviewRejectsConflictsAndFailedRunRollsBack() throws Exception {
        UUID templateId = createTemplate();
        UUID fromVersionId = publishedVersion(templateId);
        UUID toVersionId = publishRenamedVersion(templateId);
        Map<String, Object> migrationRequest =
                Map.of(
                        "templateId", templateId,
                        "fromVersionId", fromVersionId,
                        "toVersionId", toVersionId,
                        "mapping", renameMapping());

        MvcResult preview =
                mockMvc.perform(
                                post("/api/v1/attr/migrations")
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(migrationRequest)))
                        .andExpect(status().isCreated())
                        .andReturn();
        JsonNode previewBody = objectMapper.readTree(preview.getResponse().getContentAsString());
        UUID migrationId = UUID.fromString(previewBody.path("id").asString());
        assertThat(previewBody.path("status").asString()).isEqualTo("PREVIEWED");
        assertThat(previewBody.path("affectedCount").asInt()).isEqualTo(2);
        assertThat(previewBody.path("examples").size()).isEqualTo(1);

        migrationProvider.failNextRun();
        migrationProvider.watchNextRun();
        mockMvc.perform(post("/api/v1/attr/migrations/{id}/actions/run", migrationId).with(csrf()))
                .andExpect(status().isAccepted());
        assertThat(migrationProvider.awaitRun(Duration.ofSeconds(5))).isTrue();

        JsonNode failed = awaitTerminalStatus(migrationId);
        assertThat(failed.path("status").asString()).isEqualTo("FAILED");
        assertThat(failed.path("doneCount").asInt()).isZero();
        assertThat(failed.path("errorSummary").asString()).contains("迁移未完成");
        assertThat(failed.path("examples").size()).isZero();
        assertThat(migrationProvider.snapshot())
                .containsEntry("row-1", Map.of("power", new BigDecimal("5.6")))
                .containsEntry("row-2", Map.of("power", new BigDecimal("7.2")));

        MvcResult secondPreview =
                mockMvc.perform(
                                post("/api/v1/attr/migrations")
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(migrationRequest)))
                        .andExpect(status().isCreated())
                        .andReturn();
        UUID secondMigrationId =
                UUID.fromString(
                        objectMapper
                                .readTree(secondPreview.getResponse().getContentAsString())
                                .path("id")
                                .asString());
        migrationProvider.watchNextRun();
        mockMvc.perform(
                        post("/api/v1/attr/migrations/{id}/actions/run", secondMigrationId)
                                .with(csrf()))
                .andExpect(status().isAccepted());
        assertThat(migrationProvider.awaitRun(Duration.ofSeconds(5))).isTrue();
        JsonNode completed = awaitTerminalStatus(secondMigrationId);
        assertThat(completed.path("status").asString()).isEqualTo("DONE");
        assertThat(completed.path("doneCount").asInt()).isEqualTo(2);
        assertThat(completed.path("examples").size()).isZero();
        assertThat(migrationProvider.snapshot())
                .containsEntry("row-1", Map.of("ratedPower", new BigDecimal("5.6")))
                .containsEntry("row-2", Map.of("ratedPower", new BigDecimal("7.2")));

        migrationProvider.seedOccupiedTarget();
        mockMvc.perform(
                        post("/api/v1/attr/migrations")
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(migrationRequest)))
                .andExpect(status().isUnprocessableEntity());
    }

    private UUID createTemplate() throws Exception {
        MvcResult created =
                mockMvc.perform(
                                post("/api/v1/attr/templates")
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "code",
                                                                "AC_ATTR_MIGRATION",
                                                                "name",
                                                                "迁移示例",
                                                                "targetKind",
                                                                "EQUIP_CLASS",
                                                                "definition",
                                                                initialDefinition()))))
                        .andExpect(status().isCreated())
                        .andReturn();
        UUID id =
                UUID.fromString(
                        objectMapper
                                .readTree(created.getResponse().getContentAsString())
                                .path("id")
                                .asString());
        // Q-476：迁移测试保留存量编码绑定及原迁移断言，不冒充新精确HTTP输入。
        jdbcTemplate.update("update sys.attr_template set target_ref=? where id=?", TARGET_REF, id);
        return id;
    }

    private UUID publishedVersion(UUID templateId) throws Exception {
        JsonNode detail =
                objectMapper.readTree(
                        mockMvc.perform(get("/api/v1/attr/templates/{id}", templateId))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        UUID versionId = UUID.fromString(detail.path("versions").get(0).path("id").asString());
        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", versionId)
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isOk());
        return versionId;
    }

    private UUID publishRenamedVersion(UUID templateId) throws Exception {
        MvcResult created =
                mockMvc.perform(
                                post("/api/v1/attr/templates/{id}/versions", templateId)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(Map.of())))
                        .andExpect(status().isCreated())
                        .andReturn();
        JsonNode draft = objectMapper.readTree(created.getResponse().getContentAsString());
        UUID versionId = UUID.fromString(draft.path("id").asString());
        mockMvc.perform(
                        put("/api/v1/attr/versions/{id}", versionId)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "definition", renamedDefinition(),
                                                        "version", draft.path("version").asLong(),
                                                        "changeNote", "调整参数编码"))))
                .andExpect(status().isOk());
        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", versionId)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        draft.path("version").asLong() + 1))))
                .andExpect(status().isOk());
        return versionId;
    }

    private JsonNode migrationStatus(UUID migrationId) throws Exception {
        return objectMapper.readTree(
                mockMvc.perform(get("/api/v1/attr/migrations/{id}", migrationId))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
    }

    private JsonNode awaitTerminalStatus(UUID migrationId) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        JsonNode current = migrationStatus(migrationId);
        while ("RUNNING".equals(current.path("status").asString())
                && System.nanoTime() < deadline) {
            Thread.sleep(20);
            current = migrationStatus(migrationId);
        }
        return current;
    }

    private static Map<String, Object> initialDefinition() {
        return Map.of(
                "groups",
                List.of(Map.of("code", "general", "name", "通用参数", "sort", 1)),
                "fields",
                List.of(
                        Map.of(
                                "code", "power",
                                "name", "功率",
                                "type", "NUMBER",
                                "precision", 1,
                                "group", "general")));
    }

    private static Map<String, Object> renamedDefinition() {
        return Map.of(
                "groups",
                List.of(Map.of("code", "general", "name", "通用参数", "sort", 1)),
                "fields",
                List.of(
                        Map.of(
                                "code", "ratedPower",
                                "name", "额定功率",
                                "type", "NUMBER",
                                "precision", 1,
                                "group", "general")));
    }

    private static Map<String, Object> renameMapping() {
        return Map.of(
                "operations",
                List.of(Map.of("type", "RENAME_FIELD", "from", "power", "to", "ratedPower")));
    }

    @TestConfiguration
    static class MigrationProviderConfiguration {
        @Bean
        ScenarioMigrationProvider scenarioMigrationProvider(
                tools.jackson.databind.ObjectMapper objectMapper) {
            return new ScenarioMigrationProvider(objectMapper);
        }
    }

    static class ScenarioMigrationProvider implements AttrMigrationProvider {

        private final tools.jackson.databind.ObjectMapper objectMapper;
        private final Map<String, Map<String, JsonNode>> rows = new HashMap<>();
        private final AtomicBoolean failNext = new AtomicBoolean();
        private volatile CountDownLatch nextRun = new CountDownLatch(0);

        ScenarioMigrationProvider(tools.jackson.databind.ObjectMapper objectMapper) {
            this.objectMapper = objectMapper;
            rows.put("row-1", new HashMap<>(Map.of("power", objectMapper.valueToTree(5.6))));
            rows.put("row-2", new HashMap<>(Map.of("power", objectMapper.valueToTree(7.2))));
        }

        @Override
        public String targetKind() {
            return "EQUIP_CLASS";
        }

        @Override
        public synchronized MigrationImpact preview(MigrationPlan plan, UUID actorId) {
            Mapping mapping = mapping(plan.mapping());
            int affected = 0;
            List<MigrationExample> examples = new ArrayList<>();
            for (Map<String, JsonNode> row : rows.values()) {
                if (row.containsKey(mapping.from()) && row.containsKey(mapping.to())) {
                    throw new IllegalArgumentException("目标字段已有值");
                }
                if (row.containsKey(mapping.from())) {
                    affected++;
                    if (examples.isEmpty()) {
                        examples.add(
                                new MigrationExample(
                                        mapping.from(),
                                        mapping.to(),
                                        row.get(mapping.from()),
                                        row.get(mapping.from())));
                    }
                }
            }
            return new MigrationImpact(affected, examples);
        }

        @Override
        public synchronized void migrate(MigrationPlan plan, UUID actorId) {
            try {
                Map<String, Map<String, JsonNode>> migrated = new HashMap<>();
                Mapping mapping = mapping(plan.mapping());
                for (Map.Entry<String, Map<String, JsonNode>> entry : rows.entrySet()) {
                    Map<String, JsonNode> updated = new HashMap<>(entry.getValue());
                    if (updated.containsKey(mapping.from()) && updated.containsKey(mapping.to())) {
                        throw new IllegalStateException("目标字段已有值");
                    }
                    JsonNode value = updated.remove(mapping.from());
                    if (value != null) {
                        updated.put(mapping.to(), value);
                    }
                    migrated.put(entry.getKey(), updated);
                }
                if (failNext.compareAndSet(true, false)) {
                    throw new IllegalStateException("测试提供方故障");
                }
                rows.clear();
                rows.putAll(migrated);
            } finally {
                nextRun.countDown();
            }
        }

        synchronized Map<String, Map<String, BigDecimal>> snapshot() {
            Map<String, Map<String, BigDecimal>> snapshot = new HashMap<>();
            rows.forEach(
                    (key, value) -> {
                        Map<String, BigDecimal> fields = new HashMap<>();
                        value.forEach((field, node) -> fields.put(field, node.decimalValue()));
                        snapshot.put(key, fields);
                    });
            return snapshot;
        }

        void failNextRun() {
            failNext.set(true);
        }

        void watchNextRun() {
            nextRun = new CountDownLatch(1);
        }

        boolean awaitRun(Duration timeout) throws InterruptedException {
            return nextRun.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        synchronized void seedOccupiedTarget() {
            rows.put(
                    "row-3",
                    new HashMap<>(
                            Map.of(
                                    "power", objectMapper.valueToTree(8.4),
                                    "ratedPower", objectMapper.valueToTree(8.4))));
        }

        private static Mapping mapping(JsonNode json) {
            JsonNode operation = json.path("operations").get(0);
            return new Mapping(operation.path("from").asString(), operation.path("to").asString());
        }

        private record Mapping(String from, String to) {}
    }
}
