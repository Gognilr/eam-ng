package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.EquipmentEventVoidService;
import com.plant.eam.asset.app.EquipmentStatusChangeService;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@DisplayName("AC-ASSET-005 设备命令外层真实事务提交；受控返回后变更，非并发验收")
class AC_ASSET_005_EquipmentCommandCommitTest extends AuthzScenarioSupport {
    @Autowired EquipmentStatusChangeService status;
    @Autowired EquipmentEventVoidService events;
    @Autowired PlatformTransactionManager transactions;
    UUID equipment, event, role;
    static final AtomicInteger sequence = new AtomicInteger(8000000);

    void fixture() throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        for (String permission :
                List.of("asset:equipment:view", "asset:equipment:status", "asset:equipment:record"))
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'WRITE',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
        UUID classification = UUID.randomUUID();
        equipment = UUID.randomUUID();
        event = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'提交测试分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,tech_status) values(?,?,'提交测试设备',?,'S-A','D-A','RUNNING','GOOD')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification);
        authzJdbc.update(
                "insert into asset.equipment_event(id,equipment_id,event_type,occurred_at,title,attrs) values(?,?,'CUSTOM','2026-10-01T00:00:00Z','历史履历',cast(? as jsonb))",
                event,
                equipment,
                "{\"historic\":12}");
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void command(String kind) {
        if ("VOID".equals(kind))
            events.voidEvent(equipment, event, new EquipmentEventVoidRequest(0, "误录纠正"));
        else if ("USE".equals(kind))
            status.setUseStatus(equipment, new EquipmentStatusChangeRequest(0, "STANDBY", "现场调整"));
        else
            status.setTechStatus(
                    equipment, new EquipmentStatusChangeRequest(0, "DEFECTIVE", "现场评定"));
    }

    @ParameterizedTest
    @CsvSource({
        "USE,DATA",
        "TECH,DATA",
        "VOID,DATA",
        "USE,PERMISSION",
        "TECH,PERMISSION",
        "VOID,PERMISSION"
    })
    @DisplayName("AC-ASSET-005 方法返回后数据/权限变化必须阻止真实提交并整批回滚")
    void lateChangesCannotCommit(String kind, String change) throws Exception {
        fixture();
        String permission =
                "VOID".equals(kind) ? "asset:equipment:record" : "asset:equipment:status";
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                tx -> {
                                                    command(kind);
                                                    if ("DATA".equals(change))
                                                        authzJdbc.update(
                                                                "update asset.equipment_event set title='返回后篡改' where equipment_id=?",
                                                                equipment);
                                                    else
                                                        authzJdbc.update(
                                                                "delete from sys.auth_role_permission where role_id=? and permission_code=?",
                                                                role,
                                                                permission);
                                                }))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                assertThat(e.status().value())
                                        .isEqualTo("DATA".equals(change) ? 409 : 403));
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("RUNNING");
        assertThat(
                        authzJdbc.queryForObject(
                                "select tech_status from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("GOOD");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                Long.class,
                                equipment))
                .isEqualTo(1L);
        assertThat(
                        authzJdbc.queryForObject(
                                "select title from asset.equipment_event where id=?",
                                String.class,
                                event))
                .isEqualTo("历史履历");
        assertThat(
                        authzJdbc.queryForObject(
                                "select voided from asset.equipment_event where id=?",
                                Boolean.class,
                                event))
                .isFalse();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment_event where id=?",
                                Integer.class,
                                event))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_role_permission where role_id=? and permission_code=?",
                                Long.class,
                                role,
                                permission))
                .isEqualTo(1L);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and category='BUSINESS'",
                                Long.class,
                                equipment))
                .isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"USE", "TECH", "VOID"})
    @DisplayName("AC-ASSET-005 无后续变更时两状态和作废正常真实提交")
    void originalCommandCommitsNormally(String kind) throws Exception {
        fixture();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> command(kind));
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo("VOID".equals(kind) ? 0 : 1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select voided from asset.equipment_event where id=?",
                                Boolean.class,
                                event))
                .isEqualTo("VOID".equals(kind));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and category='BUSINESS'",
                                Long.class,
                                equipment))
                .isEqualTo(1L);
    }
}
