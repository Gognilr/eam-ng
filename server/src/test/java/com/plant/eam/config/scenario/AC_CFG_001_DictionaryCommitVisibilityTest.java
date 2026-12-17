package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.config.api.DictionaryTypeView;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@DisplayName("AC-CFG-001 字典共享缓存只见已提交的事务结果")
class AC_CFG_001_DictionaryCommitVisibilityTest extends DemoScenarioSupport {

    @Autowired private DictionaryApi dictionaries;
    @Autowired private PlatformTransactionManager transactions;

    @Test
    @DisplayName("AC-CFG-001 并行读取未提交时仍见旧值，提交后响应和 ETag 立即更新")
    void committedChangeCannotLeaveARepopulatedOldCache() throws Exception {
        DictionaryFixture fixture = createDictionaryFixture();
        Snapshot before = committedSnapshot(fixture);

        try (var reader = Executors.newSingleThreadExecutor()) {
            new TransactionTemplate(transactions)
                    .executeWithoutResult(
                            status -> {
                                renameFixture(fixture, "新名称");
                                try {
                                    assertThat(
                                                    reader.submit(() -> committedSnapshot(fixture))
                                                            .get(15, TimeUnit.SECONDS))
                                            .isEqualTo(before);
                                } catch (Exception exception) {
                                    throw new AssertionError("独立字典读请求未返回", exception);
                                }
                            });
        }

        Snapshot after = committedSnapshot(fixture);
        assertThat(after.name()).isEqualTo("新名称");
        assertThat(after.etag()).isNotBlank().isNotEqualTo(before.etag());
    }

    @Test
    @DisplayName("AC-CFG-001 事务可看见本次修改，但回滚不改变其他读者快照与 ETag")
    void rolledBackChangeCannotPublishATransactionLocalSnapshot() throws Exception {
        DictionaryFixture fixture = createDictionaryFixture();
        Snapshot before = committedSnapshot(fixture);

        new TransactionTemplate(transactions)
                .executeWithoutResult(
                        status -> {
                            renameFixture(fixture, "回滚名称");
                            assertThat(
                                            itemName(
                                                    dictionaries
                                                            .all()
                                                            .toArray(DictionaryTypeView[]::new),
                                                    fixture.code()))
                                    .isEqualTo("回滚名称");
                            status.setRollbackOnly();
                        });

        assertThat(committedSnapshot(fixture)).isEqualTo(before);
    }

    private DictionaryFixture createDictionaryFixture() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.approverUserId(), "sys:dict:edit");
        var editor = login(users.approverUsername(), users.approverPassword());
        var reader = login(users.authorUsername(), users.authorPassword());
        String type = "TEST_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbcTemplate.update(
                "insert into sys.cfg_dict_type (code, name, module_code, hierarchical, items_editable) values (?, ?, 'test', false, true)",
                type,
                type);
        mockMvc.perform(
                        post("/api/v1/config/dict-types/{typeCode}/items", type)
                                .session(editor)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of("code", "EXAMPLE", "name", "旧名称"))))
                .andExpect(status().isCreated());
        return new DictionaryFixture(type, editor, reader);
    }

    private void renameFixture(DictionaryFixture fixture, String name) {
        try {
            mockMvc.perform(
                            put(
                                            "/api/v1/config/dict-types/{typeCode}/items/{itemCode}",
                                            fixture.code(),
                                            "EXAMPLE")
                                    .session(fixture.editor())
                                    .with(csrf())
                                    .contentType("application/json")
                                    .content(
                                            objectMapper.writeValueAsString(
                                                    Map.of("name", name, "version", 0))))
                    .andExpect(status().isOk());
        } catch (Exception exception) {
            throw new AssertionError("修改字典失败", exception);
        }
    }

    private Snapshot committedSnapshot(DictionaryFixture fixture) {
        try {
            var response =
                    mockMvc.perform(get("/api/v1/config/dicts").session(fixture.reader()))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse();
            return new Snapshot(
                    itemName(
                            objectMapper.readValue(
                                    response.getContentAsByteArray(), DictionaryTypeView[].class),
                            fixture.code()),
                    response.getHeader(HttpHeaders.ETAG));
        } catch (Exception exception) {
            throw new AssertionError("读取字典快照失败", exception);
        }
    }

    private static String itemName(DictionaryTypeView[] values, String type) {
        return Arrays.stream(values)
                .filter(value -> type.equals(value.code()))
                .findFirst()
                .orElseThrow()
                .items()
                .stream()
                .filter(item -> "EXAMPLE".equals(item.code()))
                .findFirst()
                .orElseThrow()
                .name();
    }

    private record DictionaryFixture(String code, MockHttpSession editor, MockHttpSession reader) {}

    private record Snapshot(String name, String etag) {}
}
