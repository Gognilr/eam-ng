package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.maint.spi.WorkEvidence.*;
import com.plant.eam.maint.spi.WorkFactSource;
import com.plant.eam.maint.spi.WorkFactSource.*;
import com.plant.eam.maint.support.MaintFixture;
import com.plant.eam.support.DemoIntegrationTest;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DemoIntegrationTest
@DisplayName("AC-MAINT-014 机旁库真实实耗和完工同事务")
class AC_MAINT_014_SideMaterialTest extends MaintFixture {
    // 本场景只隔离既有的许可、质量和费用依据。材料和完工原件仍走实际责任方。
    @MockitoBean(
            name = "workPermitGate",
            extraInterfaces = com.plant.eam.specialty.spi.RecoveryGate.class)
    WorkFactSource other;

    UUID id, store = UUID.randomUUID(), item = UUID.randomUUID(), photo = UUID.randomUUID();
    String path;

    @BeforeEach
    void init() throws Exception {
        setupActor();
        configure();
        grantUserPermission(users.authorUserId(), "spare:side:view");
        grantUserPermission(users.authorUserId(), "spare:side:manage");
        session = login(users.authorUsername(), users.authorPassword());
        authzJdbc.update(
                "insert into spare.side_store(id,code,name,location_id,owner_org_id,enabled)values(?,?,'虚构机旁',?,?,true)",
                store,
                store.toString().substring(0, 15),
                tag,
                unit);
        authzJdbc.update(
                "insert into spare.side_item(id,store_id,item_name,unit,qty) values(?,?,'密封','件',5)",
                item,
                store);
        var source = UUID.randomUUID();
        when(other.supports())
                .thenReturn(Set.of(Kind.START_GATE, Kind.COMPLETE_GATE, Kind.COST, Kind.QUALITY));
        when(other.read(any(), any()))
                .thenAnswer(
                        call -> {
                            Kind k = call.getArgument(0);
                            Check check = call.getArgument(1);
                            return Optional.of(
                                    new Fact(
                                            k,
                                            call.getArgument(1),
                                            new Reference(source, Instant.EPOCH, Instant.MAX),
                                            k == Kind.COST
                                                    ? new Cost(new BigDecimal("12.50"))
                                                    : k == Kind.QUALITY
                                                            ? new Quality(
                                                                    executionRound(
                                                                            check.order(),
                                                                            check.version()),
                                                                    List.of(),
                                                                    List.of())
                                                            : new Confirmed()));
                        });
        id = pending();
        ok(id, "take", 4, Map.of());
        ok(id, "start", 5, Map.of());
        path = "/" + id + "/logs/side-materials";
    }

    Map<String, Object> line(int qty) {
        return new HashMap<>(
                Map.of("storeId", store, "itemId", item, "quantity", qty, "part", "泵体"));
    }

    BigDecimal balance() {
        return authzJdbc.queryForObject(
                "select qty from spare.side_item where id=?", BigDecimal.class, item);
    }

    @Test
    @DisplayName("AC-SPARE-005 登记暂不扣减，正式完工按稳定变动号扣一次")
    void posting() throws Exception {
        send(path, Map.of("version", 6, "lines", List.of(line(3)))).andExpect(status().isOk());
        assertThat(balance()).isEqualByComparingTo("5");
        send(path, Map.of("version", 6, "lines", List.of(line(3))))
                .andExpect(status().isConflict());
        var view =
                read(mockMvc.perform(get(BASE + path).session(session)).andExpect(status().isOk()));
        String lineId = view.path("lines").get(0).path("lineId").asText();
        assertThat(lineId).isNotBlank();
        attach(7);
        ok(id, "complete", 8, complete());
        assertThat(balance()).isEqualByComparingTo("2");
        act(id, "complete", 8, complete()).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from spare.side_txn where wo_id=? and wo_part_id=?",
                                Long.class,
                                id,
                                UUID.fromString(lineId)))
                .isOne();
        verify(other, never()).read(eq(Kind.MATERIALS), any());
        // 仅模拟退回后再次办理的起始边界。
        authzJdbc.update(
                "insert into maint.wo_execution(wo_id,version,actor,acted_at,action,command,completion_id) select wo_id,10,?,clock_timestamp(),'accept-fail','{}'::jsonb,id from maint.wo_execution where wo_id=? and action='complete'",
                users.approverUserId(),
                id);
        authzJdbc.update(
                "update maint.work_order set status='IN_PROGRESS',version=10 where id=?", id);
        var reused = line(3);
        reused.put("lineId", lineId);
        send(path, Map.of("version", 10, "lines", List.of(line(3))))
                .andExpect(status().isConflict());
        send(path, Map.of("version", 10, "lines", List.of(reused, line(1))))
                .andExpect(status().isOk());
        attach(11);
        ok(id, "complete", 12, complete());
        assertThat(balance()).isEqualByComparingTo("1");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from spare.side_txn where wo_id=?",
                                Long.class,
                                id))
                .isEqualTo(2L);
    }

    void attach(int v) throws Exception {
        if (v == 7) {
            detachedPhoto(id, photo);
            authzJdbc.update("update sys.file_ref set removed=false where file_id=?", photo);
        }
        send(
                        "/" + id + "/logs",
                        Map.of(
                                "version",
                                v,
                                "photoId",
                                photo,
                                "shutdownStart",
                                "2020-01-01T23:59:00+08:00",
                                "shutdownEnd",
                                "2020-01-02T00:17:00+08:00"))
                .andExpect(status().isOk());
    }

    Map<String, Object> complete() {
        return Map.of(
                "record",
                Map.of(
                        "part",
                        "泵体",
                        "mode",
                        "异响",
                        "cause",
                        "磨损",
                        "measure",
                        "更换密封",
                        "repairResult",
                        "FULL",
                        "techStatus",
                        "GOOD"));
    }

    @Test
    @DisplayName("AC-SPARE-005 伪造原行、串库、库存不足时回滚，不能留半笔扣库")
    void insufficient() throws Exception {
        var foreign = line(2);
        foreign.put("lineId", UUID.randomUUID());
        send(path, Map.of("version", 6, "lines", List.of(foreign)))
                .andExpect(status().isConflict());
        var otherStore = line(2);
        otherStore.put("storeId", UUID.randomUUID());
        send(path, Map.of("version", 6, "lines", List.of(otherStore)))
                .andExpect(status().isNotFound());
        send(path, Map.of("version", 6, "lines", List.of())).andExpect(status().isBadRequest());
        send(path, Map.of("version", 6, "lines", List.of(line(3), line(4))))
                .andExpect(status().isOk());
        attach(7);
        act(id, "complete", 8, complete()).andExpect(status().isConflict());
        assertThat(balance()).isEqualByComparingTo("5");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from spare.side_txn where wo_id=?",
                                Long.class,
                                id))
                .isZero();
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(8);
    }

    @Test
    @DisplayName("AC-SPARE-005 选料不暴露其他保管单位、未启用库和账面数量")
    void choices() throws Exception {
        for (boolean active : List.of(true, false)) {
            var otherStore = UUID.randomUUID();
            authzJdbc.update(
                    "insert into spare.side_store(id,code,name,location_id,owner_org_id,enabled)values(?,?,'不可选库',?,?,?)",
                    otherStore,
                    otherStore.toString().substring(0, 15),
                    tag,
                    active ? createDemoUsers().authorOrgId() : unit,
                    active);
            authzJdbc.update(
                    "insert into spare.side_item(id,store_id,item_name,unit,qty) values(?,?,'不可选物料','件',5)",
                    UUID.randomUUID(),
                    otherStore);
        }
        var view =
                read(mockMvc.perform(get(BASE + path).session(session)).andExpect(status().isOk()));
        assertThat(view.path("choices").size()).isOne();
        assertThat(view.path("choices").get(0).path("itemId").asText()).isEqualTo(item.toString());
        assertThat(view.path("choices").toString()).doesNotContain("quantity", "不可选", "amount");
    }

    private void rework(int version) {
        authzJdbc.update(
                """
          insert into maint.wo_execution(wo_id,version,actor,acted_at,action,command,completion_id)
          select wo_id,?,?,clock_timestamp(),'accept-fail','{}'::jsonb,id from maint.wo_execution
          where wo_id=? and action='complete' order by version desc limit 1
          """,
                version,
                users.approverUserId(),
                id);
        authzJdbc.update(
                "update maint.work_order set status='IN_PROGRESS',version=? where id=?",
                version,
                id);
    }

    @Test
    @DisplayName("AC-SPARE-005 两行实耗原样重提、追加、退回与重放，保留净用量")
    void realReturn() throws Exception {
        send(path, Map.of("version", 6, "lines", List.of(line(1), line(1))))
                .andExpect(status().isOk());
        var rows =
                read(mockMvc.perform(get(BASE + path).session(session)).andExpect(status().isOk()))
                        .path("lines");
        attach(7);
        ok(id, "complete", 8, complete());
        assertThat(balance()).isEqualByComparingTo("3");
        rework(10);
        send(path, Map.of("version", 10, "lines", rows)).andExpect(status().isOk());
        attach(11);
        ok(id, "complete", 12, complete());
        assertThat(balance()).isEqualByComparingTo("3");
        rework(14);
        send(path, Map.of("version", 14, "lines", List.of(rows.get(0), rows.get(1), line(1))))
                .andExpect(status().isOk());
        var latest =
                read(mockMvc.perform(get(BASE + path).session(session)).andExpect(status().isOk()))
                        .path("lines");
        attach(15);
        ok(id, "complete", 16, complete());
        assertThat(balance()).isEqualByComparingTo("2");
        rework(18);
        send(path, Map.of("version", 18, "lines", latest)).andExpect(status().isOk());
        String endpoint = "/" + id + "/logs/side-returns";
        var options =
                read(
                        mockMvc.perform(get(BASE + endpoint).session(session))
                                .andExpect(status().isOk()));
        assertThat(options.size()).isEqualTo(3);
        String origin = rows.get(0).path("lineId").asText();
        var data =
                new HashMap<String, Object>(
                        Map.of("version", 19, "lineId", origin, "quantity", 1, "reason", "现场核实退回"));
        var invalid = new HashMap<>(data);
        invalid.put("quantity", 2);
        send(endpoint, invalid).andExpect(status().isConflict());
        invalid.put("quantity", 1);
        invalid.put("lineId", UUID.randomUUID());
        send(endpoint, invalid).andExpect(status().isConflict());
        send(endpoint, data).andExpect(status().isOk());
        send(endpoint, data).andExpect(status().isConflict());
        data.put("version", 20);
        send(endpoint, data).andExpect(status().isConflict());
        assertThat(balance()).isEqualByComparingTo("2");
        attach(20);
        ok(id, "complete", 21, complete());
        assertThat(balance()).isEqualByComparingTo("3");
        act(id, "complete", 21, complete()).andExpect(status().isConflict());
        rework(23);
        send(path, Map.of("version", 23, "lines", latest)).andExpect(status().isOk());
        attach(24);
        ok(id, "complete", 25, complete());
        assertThat(balance()).isEqualByComparingTo("3");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from spare.side_txn where wo_id=?",
                                Integer.class,
                                id))
                .isEqualTo(4);
        assertThat(
                        authzJdbc.queryForObject(
                                """
        select count(*) from spare.side_txn t join spare.side_txn o on t.original_txn_id=o.id
        where t.wo_id=? and o.wo_part_id=? and o.direction='OUT' and t.direction='RETURN' and t.qty=1
        """,
                                Integer.class,
                                id,
                                UUID.fromString(origin)))
                .isOne();
    }
}
