package com.plant.eam.print.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.file.api.FileApi;
import com.plant.eam.print.app.PrintJobs;
import com.plant.eam.print.app.PrintService;
import com.plant.eam.print.spi.PrintDataProvider;
import com.plant.eam.support.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.security.core.context.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@Import(AC_PRT_001_VersionedModelTest.Provider.class)
class AC_PRT_001_VersionedModelTest extends DemoScenarioSupport {
    @Autowired PrintService print;
    @Autowired PrintJobs jobs;
    @Autowired FileApi files;

    @Test
    @DisplayName("AC-PRT-001 受控单据共用发布版本和模型；发布不可改、新草稿不影响当前票面；非真实作业许可/App 联调")
    void immutableVersionAndCurrentModel() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "sys:print:edit");
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            UUID docId = createRequest(users, session);
            SecurityContextHolder.setContext(
                    (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
            var template =
                    print.create(
                            "CONTROLLED_" + UUID.randomUUID().toString().replace("-", ""),
                            "受控打印",
                            "DEMO_REQ",
                            "A4",
                            "PORTRAIT");
            var version = template.versions().getFirst();
            assertThat(template.availableActions()).doesNotContain("new-draft");
            JsonNode layout =
                    objectMapper.readTree(
                            "{\"sections\":[{\"title\":\"受控单据\",\"fields\":[{\"path\":\"title\",\"label\":\"标题\"}]}]}");
            version =
                    print.save(
                            version.id(),
                            version.version(),
                            "",
                            "",
                            layout,
                            objectMapper.readTree("{\"title\":\"预览标题\"}"));
            assertThat(print.preview(version.id())).contains("预览标题");
            version = print.publish(version.id(), version.version());
            assertThat(print.detail(template.id()).availableActions()).contains("new-draft");
            var model = print.model(template.code(), docId);
            assertThat(model.versionNo()).isEqualTo(1);
            assertThat(model.html()).contains("受控模型");
            assertThat(model.model().get("title")).isEqualTo("受控模型");
            var published = version;
            assertThatThrownBy(
                            () ->
                                    print.save(
                                            published.id(),
                                            published.version(),
                                            "<p>changed</p>",
                                            "",
                                            null,
                                            null))
                    .hasMessageContaining("状态");
            var next = print.newDraft(template.id());
            assertThat(next.versionNo()).isEqualTo(2);
            print.save(next.id(), next.version(), "<p>new draft</p>", "", null, null);
            assertThat(print.model(template.code(), docId).versionNo()).isEqualTo(1);
            assertThat(print.model(template.code(), docId).html()).isEqualTo(model.html());
            var accepted = jobs.create(template.code(), List.of(docId));
            long deadline = System.nanoTime() + java.time.Duration.ofSeconds(45).toNanos();
            var completed = jobs.job(accepted.id());
            while (completed.status().equals("RUNNING") && System.nanoTime() < deadline) {
                Thread.sleep(50);
                completed = jobs.job(accepted.id());
            }
            assertThat(completed.status()).isEqualTo("DONE");
            assertThat(files.content(completed.fileId(), false).content())
                    .startsWith("%PDF-".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.prt_log where doc_id=?",
                                    Integer.class,
                                    docId))
                    .isEqualTo(1);
            var other = login(users.approverUsername(), users.approverPassword());
            SecurityContextHolder.setContext(
                    (SecurityContext) other.getAttribute("SPRING_SECURITY_CONTEXT"));
            assertThatThrownBy(() -> print.model(template.code(), docId))
                    .hasMessageContaining("不存在");
            assertThatThrownBy(() -> print.newDraft(template.id())).hasMessageContaining("权限");
            assertThatThrownBy(() -> jobs.job(accepted.id())).hasMessageContaining("不存在");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @TestConfiguration
    static class Provider {
        @Bean
        PrintDataProvider controlledPrint(ObjectMapper mapper) {
            return new PrintDataProvider() {
                public String docType() {
                    return "DEMO_REQ";
                }

                public JsonNode model(UUID id) {
                    return mapper.valueToTree(Map.of("title", "受控模型"));
                }
            };
        }
    }
}
