package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.maint.support.MaintFixture;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.ResultActions;

@DemoIntegrationTest
@DisplayName("AC-MAINT-003 报修原件与派工依据")
class AC_MAINT_003_RepairDeskTest extends MaintFixture {
    private static final String ROOT = "/api/v1/maint/desk";

    private ResultActions request(String url, UUID key, Object input) throws Exception {
        return mockMvc.perform(
                post(ROOT + url)
                        .session(session)
                        .with(csrf())
                        .header("Idempotency-Key", key)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(input)));
    }

    @Test
    @DisplayName("AC-MAINT-003 丢回执重试不重新绑定规则或创建第二张单，异内容不能占用原号")
    void receipt() throws Exception {
        setupActor();
        configure();
        var key = UUID.randomUUID();
        var form = report();
        var input = Map.of("report", form, "photos", List.of());
        var id =
                UUID.fromString(
                        read(request("", key, input).andExpect(status().isOk()))
                                .path("id")
                                .asText());
        facts(id, 0);
        var retry = read(request("", key, input).andExpect(status().isOk()));
        assertThat(retry.path("id").asText()).isEqualTo(id.toString());
        assertThat(retry.path("appliedVersion").asInt()).isZero();
        form.put("symptom", "别处松动");
        request("", key, input).andExpect(status().isConflict());
        ok(id, "submit", 2, Map.of());
        var detail =
                read(
                        mockMvc.perform(get(ROOT + "/" + id).session(session))
                                .andExpect(status().isOk()));
        assertThat(detail.path("recommendedOrgId").asText()).isEqualTo(unit.toString());
        assertThat(detail.path("order").path("pinned").size()).isEqualTo(7);
        assertThat(detail.path("order").path("version").asInt()).isEqualTo(3);
    }

    @Test
    @DisplayName("AC-MAINT-019 只计已受理的快捷选项，重投不加频次，未配置的编码不计")
    void countOnlySelections() throws Exception {
        setupActor();
        configure();
        authzJdbc.update(
                """
                insert into sys.cfg_dict_item(type_code,code,name) values('WO_PHENOMENON','OTHER','其他')
                on conflict(type_code,code) do nothing
                """);
        UUID type =
                authzJdbc.queryForObject(
                        "select class_id from asset.equipment where id=?", UUID.class, old);
        var key = UUID.randomUUID();
        var input = Map.of("report", report(), "photos", List.of(), "phenomenon", "OTHER");
        request("", key, input).andExpect(status().is4xxClientError());
        authzJdbc.update(
                """
                insert into maint.class_phenomenon(created_at,created_by,updated_at,updated_by,class_id,phenomenon_code)
                values(current_timestamp,?,current_timestamp,?,?,'OTHER')
                """,
                users.authorUserId(),
                users.authorUserId(),
                type);
        request("", key, input).andExpect(status().isOk());
        request("", key, input).andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                """
                select use_count from maint.pick_stat where kind='PHENOMENON' and class_id=? and code='OTHER'
                """,
                                Integer.class,
                                type))
                .isOne();
    }

    @Test
    @DisplayName("AC-MAINT-004 同号拒单只发生一次，失权不能回放")
    void refuse() throws Exception {
        setupActor();
        configure();
        var id = pending();
        var key = UUID.randomUUID();
        var url = "/" + id + "/actions/refuse";
        var input = Map.of("version", 4, "reason", "需核对专业");
        request(url, key, input).andExpect(status().isOk());
        request(url, key, input).andExpect(status().isOk());
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(5);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_action where wo_id=? and action='refuse'",
                                Long.class,
                                id))
                .isOne();
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and 'WO'=any(doc_types)", role);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        request(url, key, input).andExpect(status().isNotFound());
    }
}
