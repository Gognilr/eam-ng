package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.api.EquipmentSubRowApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 Q-516子表修订持久化/当前读取，真实IAM/嵌入PG，非保存验收")
class AC_ASSET_003_SubRowRevisionTest extends AuthzScenarioSupport {
    @Autowired EquipmentSubRowApi rows;
    UUID equipment, version, baseline;

    void fixture() throws Exception {
        var users = createDemoUsers();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                authorRoleId(users));
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                authorRoleId(users));
        UUID classification = UUID.randomUUID(), template = UUID.randomUUID();
        equipment = UUID.randomUUID();
        version = UUID.randomUUID();
        baseline = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'修订分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,'EQ0000001','历史设备',?,'S-A','D-A','SCRAPPED')",
                equipment,
                classification);
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'修订模板','EQUIP_CLASS',?,false)",
                template,
                template.toString(),
                classification.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb))",
                version,
                template,
                "{\"fields\":[],\"subtables\":[]}");
        authzJdbc.update(
                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id,version) values(?,?,'ROWS',1,cast(? as jsonb),?,4)",
                baseline,
                equipment,
                "{\"historic\":12}",
                version);
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    UUID revision(int number, int count) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment_sub_revision(id,equipment_id,subtable_code,revision_no,attr_version_id,row_count) values(?,?,'ROWS',?,?,?)",
                id,
                equipment,
                number,
                version,
                count);
        return id;
    }

    @Test
    @DisplayName("AC-ASSET-003 存在原基线时新修订允许相同行号，读取只取最新且历史原值不变")
    void currentRevisionRetainsBaselineAndOldRevision() throws Exception {
        fixture();
        assertThat(rows.list(equipment, "ROWS")).extracting(r -> r.id()).containsExactly(baseline);
        UUID first = revision(1, 1), second = revision(2, 1), current = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id,revision_id) values(?,?,'ROWS',1,cast(? as jsonb),?,?)",
                UUID.randomUUID(),
                equipment,
                "{\"historic\":20}",
                version,
                first);
        authzJdbc.update(
                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id,revision_id) values(?,?,'ROWS',1,cast(? as jsonb),?,?)",
                current,
                equipment,
                "{\"historic\":30}",
                version,
                second);
        assertThat(rows.list(equipment, "ROWS")).extracting(r -> r.id()).containsExactly(current);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_row where equipment_id=?",
                                Long.class,
                                equipment))
                .isEqualTo(3L);
        var original =
                authzJdbc.queryForMap(
                        "select data::text,version,attr_version_id,revision_id from asset.equipment_sub_row where id=?",
                        baseline);
        assertThat(original.get("data")).isEqualTo("{\"historic\": 12}");
        assertThat(original.get("version")).isEqualTo(4);
        assertThat(original.get("attr_version_id")).isEqualTo(version);
        assertThat(original.get("revision_id")).isNull();
    }

    @Test
    @DisplayName("AC-ASSET-003 空修订不回退旧行，其他子表基线仍可读")
    void emptyRevisionIsAnEffectiveEmptyTable() throws Exception {
        fixture();
        revision(1, 0);
        assertThat(rows.list(equipment, "ROWS")).isEmpty();
        UUID other = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id) values(?,?,'OTHER',1,'{}'::jsonb,?)",
                other,
                equipment,
                version);
        assertThat(rows.list(equipment, "OTHER")).extracting(r -> r.id()).containsExactly(other);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_row where id=?",
                                Long.class,
                                baseline))
                .isEqualTo(1L);
    }

    @Test
    @DisplayName("AC-ASSET-003 修订唯一/同修订行号唯一及跨子表挂接由DDL拒绝")
    void revisionConstraintsRejectWrongOwnership() throws Exception {
        fixture();
        UUID revision = revision(1, 1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from pg_constraint where conrelid='asset.equipment_sub_row'::regclass and contype='f' and confrelid='asset.equipment_sub_revision'::regclass",
                                Long.class))
                .isEqualTo(1L);
        // 使用保存点保留每个真实DDL失败，避免PG已中止状态影响后续断言。
        constraintFailure(() -> revision(1, 1));
        constraintFailure(
                () ->
                        authzJdbc.update(
                                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id,revision_id) values(?,?,'OTHER',1,'{}'::jsonb,?,?)",
                                UUID.randomUUID(),
                                equipment,
                                version,
                                revision));
        authzJdbc.update(
                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id,revision_id) values(?,?,'ROWS',1,'{}'::jsonb,?,?)",
                UUID.randomUUID(),
                equipment,
                version,
                revision);
        constraintFailure(
                () ->
                        authzJdbc.update(
                                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id,revision_id) values(?,?,'ROWS',1,'{}'::jsonb,?,?)",
                                UUID.randomUUID(),
                                equipment,
                                version,
                                revision));
    }

    void constraintFailure(Runnable attempt) {
        authzJdbc.execute(
                (org.springframework.jdbc.core.ConnectionCallback<Void>)
                        connection -> {
                            var point = connection.setSavepoint();
                            assertThatThrownBy(attempt::run)
                                    .isInstanceOf(
                                            org.springframework.dao.DataIntegrityViolationException
                                                    .class);
                            connection.rollback(point);
                            connection.releaseSavepoint(point);
                            return null;
                        });
    }
}
