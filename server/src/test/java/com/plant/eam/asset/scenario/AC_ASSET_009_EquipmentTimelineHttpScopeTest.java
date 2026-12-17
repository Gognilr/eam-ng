package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.asset.app.EquipmentEventActions;
import com.plant.eam.asset.app.EquipmentHistoryQueryService;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-009 设备履历读取范围与原始摘要；工单关闭联调另验")
class AC_ASSET_009_EquipmentTimelineHttpScopeTest extends AuthzScenarioSupport {
    @Autowired EquipmentApi equipmentApi;
    @Autowired EquipmentEventActions eventActions;

    // 真实 PostgreSQL 和身份；在行读出后确定性变更夹具，不依赖线程调度。
    private EquipmentHistoryQueryService afterPageRead(Runnable change) {
        var intercepted =
                new JdbcTemplate(authzJdbc.getDataSource()) {
                    boolean pending = true;

                    @Override
                    public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
                        var rows = super.query(sql, mapper, args);
                        if (pending) {
                            pending = false;
                            change.run();
                        }
                        return rows;
                    }
                };
        return new EquipmentHistoryQueryService(
                intercepted, equipmentApi, objectMapper, eventActions);
    }

    @Test
    void doesNotReturnThePreVoidRowWhenVersionChangesAfterHydration() throws Exception {
        var user = createDemoUsers();
        authorize(user, true);
        var own = equipment("EQ0000001", "D-A");
        var row = UUID.randomUUID();
        event(row, own, "CUSTOM", false);
        var session = login(user.authorUsername(), user.authorPassword());
        var previous = SecurityContextHolder.getContext();
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            var query =
                    afterPageRead(
                            () ->
                                    assertThat(
                                                    authzJdbc.update(
                                                            "update asset.equipment_event set voided=true,void_reason='测试作废',version=version+1 where id=? and equipment_id=?",
                                                            row,
                                                            own))
                                            .isEqualTo(1));
            assertThatThrownBy(() -> query.timeline(own, "CUSTOM", 1, 20))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            ex ->
                                    assertThat(ex.code())
                                            .isEqualTo(CommonErrors.VERSION_CONFLICT.code()));
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    @Test
    void unchangedWindowUsesCurrentTotalWhenAnotherMatchingRowIsAppended() throws Exception {
        var user = createDemoUsers();
        authorize(user, true);
        var own = equipment("EQ0000001", "D-A");
        var newest = UUID.fromString("00000000-0000-0000-0000-000000000002");
        var older = UUID.fromString("00000000-0000-0000-0000-000000000001");
        event(newest, own, "CUSTOM", false);
        var session = login(user.authorUsername(), user.authorPassword());
        var previous = SecurityContextHolder.getContext();
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            var page =
                    afterPageRead(() -> event(older, own, "CUSTOM", false))
                            .timeline(own, "CUSTOM", 1, 1);
            assertThat(page.total()).isEqualTo(2);
            assertThat(page.items())
                    .singleElement()
                    .satisfies(row -> assertThat(row.id()).isEqualTo(newest));
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    void authorize(DemoUsers user, boolean permission) {
        if (permission)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                    authorRoleId(user));
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                authorRoleId(user));
    }

    UUID equipment(String code, String domain) {
        UUID classification = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'履历测试分类',?,'S-A')",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,tech_status) values(?,?,'历史设备',?,'S-A',?,'SCRAPPED','BAD')",
                id,
                code,
                classification,
                domain);
        return id;
    }

    void event(UUID id, UUID equipment, String type, boolean voided) {
        authzJdbc.update(
                "insert into asset.equipment_event(id,equipment_id,event_type,record_type_code,occurred_at,title,description,attrs,source_doc_type,source_doc_id,source_doc_no,operator_name,voided,void_reason,version) values(?,?,?,?,'2026-10-01T00:00:00Z'::timestamptz,'历史摘要','原始描述',cast(? as jsonb),'TEST_HISTORY',?,'历史来源编号','测试操作员',?,?,2)",
                id,
                equipment,
                type,
                "CUSTOM".equals(type) ? "BATTERY" : null,
                "{\"downtimeHours\":3,\"cause\":\"测试原因\"}",
                UUID.randomUUID(),
                voided,
                voided ? "误录保留" : null);
    }

    @Test
    void readsTimelineInStableOrderAndRetainsVoidedOriginalSummary() throws Exception {
        var user = createDemoUsers();
        authorize(user, true);
        UUID own = equipment("EQ0000001", "D-A");
        UUID foreign = equipment("EQ0000002", "D-B");
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000001"),
                second = UUID.fromString("00000000-0000-0000-0000-000000000002");
        event(first, own, "CUSTOM", true);
        event(second, own, "REPAIR", false);
        event(UUID.randomUUID(), foreign, "REPAIR", false);
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/timeline", own)
                                .param("size", "1")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(second.toString()))
                .andExpect(jsonPath("$.items[0].equipmentId").value(own.toString()))
                .andExpect(jsonPath("$.items[0].attrs.downtimeHours").value(3))
                .andExpect(jsonPath("$.items[0].sourceDocNo").value("历史来源编号"));
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/timeline", own)
                                .param("size", "1")
                                .param("page", "2")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(first.toString()))
                .andExpect(jsonPath("$.items[0].voided").value(true))
                .andExpect(jsonPath("$.items[0].voidReason").value("误录保留"))
                .andExpect(jsonPath("$.items[0].version").value(2));
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/timeline", own)
                                .param("eventType", "CUSTOM")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].recordTypeCode").value("BATTERY"));
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/timeline", own)
                                .param("page", "2")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void emptyHistoryStillRequiresVisibleParentAndValidQuery() throws Exception {
        var user = createDemoUsers();
        authorize(user, true);
        UUID own = equipment("EQ0000001", "D-A"), foreign = equipment("EQ0000002", "D-B");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/timeline", own).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.items").isEmpty());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/timeline", foreign).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/timeline", UUID.randomUUID())
                                .session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/timeline", own)
                                .param("eventType", "REPAIR' OR 1=1--")
                                .session(session))
                .andExpect(status().isBadRequest());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/timeline", own)
                                .param("size", "501")
                                .session(session))
                .andExpect(status().isBadRequest());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/timeline", own)
                                .param("page", "0")
                                .session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    void timelineRequiresEquipmentPermission() throws Exception {
        var user = createDemoUsers();
        authorize(user, false);
        UUID own = equipment("EQ0000001", "D-A");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/timeline", own).session(session))
                .andExpect(status().isForbidden());
    }
}
