package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.maint.spi.WorkEvidence;
import com.plant.eam.maint.support.MaintFixture;
import com.plant.eam.support.DemoIntegrationTest;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

@DemoIntegrationTest
@DisplayName("AC-MAINT-013 现场原件与外委登记边界")
class AC_MAINT_013_FieldRecordsTest extends MaintFixture {
    @MockitoBean WorkEvidence evidence;
    UUID id;

    @BeforeEach
    void prepare() throws Exception {
        setupActor();
        configure();
        id = pending();
        ok(id, "take", 4, Map.of());
    }

    ResultActions submit(String action, UUID key, int version, Map<String, Object> input)
            throws Exception {
        var body = new LinkedHashMap<>(input);
        body.put("version", version);
        return mockMvc.perform(
                post("/api/v1/maint/execution/" + id + "/actions/" + action)
                        .session(session)
                        .with(csrf())
                        .header("Idempotency-Key", key)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(body)));
    }

    @Test
    @DisplayName("AC-MAINT-005 未核许可不得用到场记录开工")
    void noPermit() throws Exception {
        submit("arrive", UUID.randomUUID(), 5, Map.of("text", "错误设备"))
                .andExpect(status().isConflict());
        submit("start", UUID.randomUUID(), 5, Map.of()).andExpect(status().isConflict());
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(5);
    }

    @Test
    @DisplayName("AC-MAINT-006 外证号不能代替责任方核实")
    void externalNumber() throws Exception {
        submit("start", UUID.randomUUID(), 5, Map.of("text", "虚构外证"))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("AC-MAINT-018 办公会话不能冒充受控终端发起开工")
    void fieldOnly() throws Exception {
        mockMvc.perform(
                        post("/mapi/v1/maint/execution/" + id + "/actions/start")
                                .session(session)
                                .header("Idempotency-Key", UUID.randomUUID())
                                .with(csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(Map.of("version", 5))))
                .andExpect(status().is4xxClientError());
        assertThat(getOrder(id).path("status").asText()).isEqualTo("PREPARING");
    }

    @Test
    @DisplayName("AC-MAINT-020 不在本执行单位的属地人员无权代办")
    void differentWorker() throws Exception {
        session = local();
        submit("arrive", UUID.randomUUID(), 5, Map.of("text", "虚构泵"))
                .andExpect(status().is4xxClientError());
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(5);
    }

    @Test
    @DisplayName("AC-MAINT-013 无送修单位、送修清单和照片不得记为已放行")
    void noPass() throws Exception {
        start();
        submit("outsource", UUID.randomUUID(), 6, Map.of("text", "外修"))
                .andExpect(status().is4xxClientError());
        assertThat(getOrder(id).path("status").asText()).isEqualTo("IN_PROGRESS");
    }

    void start() throws Exception {
        when(evidence.verified(any()))
                .thenReturn(
                        Optional.of(
                                new WorkEvidence.Proof(
                                        UUID.randomUUID(), null, null, null, null, null, null)));
        ok(id, "start", 5, Map.of());
    }

    @Test
    @DisplayName("AC-SPARE-005 先领三件，分次装用，冲正后实退，重复发送不二扣")
    void postings() throws Exception {
        grantUserPermission(users.authorUserId(), "spare:side:view");
        grantUserPermission(users.authorUserId(), "spare:side:manage");
        session = login(users.authorUsername(), users.authorPassword());
        UUID store = UUID.randomUUID(), item = UUID.randomUUID(), key = UUID.randomUUID();
        authzJdbc.update(
                "insert into spare.side_store(id,code,name,location_id,owner_org_id,enabled) values(?,?,'虚构机旁',?,?,true)",
                store,
                store.toString().substring(0, 20),
                tag,
                unit);
        authzJdbc.update(
                "insert into spare.side_item(id,store_id,item_name,unit,qty) values(?,?,'密封','件',5)",
                item,
                store);
        start();
        var input =
                Map.<String, Object>of(
                        "source", "SIDE", "storeId", store, "itemId", item, "quantity", 3);
        submit("issue", key, 6, input).andExpect(status().isOk());
        submit("issue", key, 6, input).andExpect(status().isOk());
        UUID line = action(7);
        submit("use", UUID.randomUUID(), 7, Map.of("original", line, "quantity", 1, "text", "泵体"))
                .andExpect(status().isOk());
        submit("use", UUID.randomUUID(), 8, Map.of("original", line, "quantity", 2, "text", "泵体"))
                .andExpect(status().isOk());
        submit(
                        "return-stock",
                        UUID.randomUUID(),
                        9,
                        Map.of("original", line, "quantity", 1, "text", "未用"))
                .andExpect(status().isConflict());
        submit(
                        "reverse-use",
                        UUID.randomUUID(),
                        9,
                        Map.of("original", action(9), "quantity", 1, "text", "更正"))
                .andExpect(status().isOk());
        UUID back = UUID.randomUUID();
        for (int i = 0; i < 2; i++)
            submit("return-stock", back, 10, Map.of("original", line, "quantity", 1, "text", "已退"))
                    .andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select qty from spare.side_item where id=?",
                                BigDecimal.class,
                                item))
                .isEqualByComparingTo("3");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from spare.side_txn where wo_id=?",
                                Integer.class,
                                id))
                .isEqualTo(2);
    }

    UUID action(int version) {
        return authzJdbc.queryForObject(
                "select id from maint.wo_action where wo_id=? and version=?",
                UUID.class,
                id,
                version);
    }

    @Test
    @DisplayName("AC-SPARE-004 外部资料未共享时保留真实单行凭据，不扣机旁库存")
    void manual() throws Exception {
        start();
        var item =
                Map.<String, Object>of(
                        "source",
                        "SERVICE",
                        "name",
                        "密封",
                        "unit",
                        "件",
                        "quantity",
                        2,
                        "reference",
                        "虚构领用单第七行");
        submit("issue", UUID.randomUUID(), 6, item).andExpect(status().isOk());
        submit("issue", UUID.randomUUID(), 7, item).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from spare.side_txn where wo_id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-SPARE-006 未共享的仓别不合计、不补零")
    void unknown() throws Exception {
        var response =
                read(
                        mockMvc.perform(get("/api/v1/maint/execution/" + id).session(session))
                                .andExpect(status().isOk()));
        assertThat(response.path("unavailable").toString()).contains("仓储", "运维");
    }

    @Test
    @DisplayName("AC-MAINT-017 机具单价按实际日期取原版本，改价必须写明原因")
    void rateSource() throws Exception {
        grantUserPermission(users.authorUserId(), "maint:rate:edit");
        grantUserPermission(users.authorUserId(), "maint:wo:cost");
        session = login(users.authorUsername(), users.authorPassword());
        start();
        var rate =
                Map.of(
                        "kind",
                        "MACHINE",
                        "code",
                        "CRANE",
                        "name",
                        "虚构吊车",
                        "unit",
                        "台班",
                        "price",
                        100,
                        "fromDate",
                        "2000-01-01");
        submit("publish-rate", UUID.randomUUID(), 6, Map.of("rate", rate))
                .andExpect(status().isOk());
        var version =
                authzJdbc.queryForObject(
                        "select id from maint.work_rate where code='CRANE'", UUID.class);
        var input =
                new HashMap<String, Object>(
                        Map.of(
                                "original",
                                version,
                                "workDate",
                                "2000-01-02",
                                "quantity",
                                2,
                                "price",
                                99));
        submit("cost", UUID.randomUUID(), 7, input).andExpect(status().isConflict());
        input.put("text", "虚构核价依据");
        submit("cost", UUID.randomUUID(), 7, input).andExpect(status().isOk());
    }
}
