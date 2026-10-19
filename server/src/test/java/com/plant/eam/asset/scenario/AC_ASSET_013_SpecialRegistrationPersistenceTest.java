package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-013 Q-560特种设备登记持久化；非登记HTTP或检验联调")
class AC_ASSET_013_SpecialRegistrationPersistenceTest extends PostgresTestSupport {
    @Autowired JdbcTemplate jdbc;

    @Test
    @DisplayName("AC-ASSET-013 登记表由实际迁移提供")
    void registrationTableExists() {
        assertThat(
                        jdbc.queryForObject(
                                "select to_regclass('asset.special_equipment_reg')::text",
                                String.class))
                .isEqualTo("asset.special_equipment_reg");
    }

    UUID equipment() {
        UUID c = UUID.randomUUID(), e = UUID.randomUUID();
        jdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'登记测试分类','TEST')",
                c,
                "/" + c + "/",
                c.toString());
        jdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,use_status) values(?,?,'登记测试设备',?,'TEST','STANDBY')",
                e,
                "EQ" + e.toString().replace("-", "").substring(0, 7).toUpperCase(Locale.ROOT),
                c);
        return e;
    }

    UUID insert(UUID equipment) {
        return jdbc.queryForObject(
                "insert into asset.special_equipment_reg(equipment_id) values(?) returning id",
                UUID.class,
                equipment);
    }

    @Test
    @DisplayName("AC-ASSET-013 可空登记原值不补写；UUIDv7与B默认具备，父档案不变")
    void preservesUnknownFieldsAndParent() {
        UUID e = equipment();
        var parent = jdbc.queryForMap("select * from asset.equipment where id=?", e);
        UUID id = insert(e);
        var row = jdbc.queryForMap("select * from asset.special_equipment_reg where id=?", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(row)
                .containsEntry("equipment_id", e)
                .containsEntry("version", 0)
                .containsEntry("next_date_manual", false)
                .containsEntry("attrs", null)
                .containsEntry("attr_version_id", null)
                .containsEntry("next_inspection_date", null)
                .containsEntry("inspection_cycle_months", null)
                .containsEntry("reg_cert_no", null);
        assertThat(row.get("created_at")).isNotNull();
        assertThat(jdbc.queryForMap("select * from asset.equipment where id=?", e))
                .isEqualTo(parent);
    }

    @Test
    @DisplayName("AC-ASSET-013 原登记字段与手工日期可独立保存，不按周期隐式重算")
    void storesOriginalRegistrationAndDates() {
        UUID e = equipment(), id = insert(e), template = UUID.randomUUID();
        var parent = jdbc.queryForMap("select * from asset.equipment where id=?", e);
        LocalDate last = LocalDate.of(2024, 1, 31), next = LocalDate.of(2025, 3, 7);
        jdbc.update(
                "update asset.special_equipment_reg set reg_cert_no=?,register_code=?,device_code=?,internal_no=?,inspection_org=?,last_inspection_date=?,inspection_conclusion=?,inspection_cycle_months=?,next_inspection_date=?,next_date_manual=true,safety_grade=?,attrs=?::jsonb,attr_version_id=? where id=?",
                "TEST-CERT",
                "TEST-REGISTER",
                "TEST-DEVICE",
                "TEST-INTERNAL",
                "测试检验机构",
                last,
                "测试结论",
                12,
                next,
                "TEST",
                "{\"original\":\"登记原字段\"}",
                template,
                id);
        var row = jdbc.queryForMap("select * from asset.special_equipment_reg where id=?", id);
        assertThat(row)
                .containsEntry("reg_cert_no", "TEST-CERT")
                .containsEntry("register_code", "TEST-REGISTER")
                .containsEntry("device_code", "TEST-DEVICE")
                .containsEntry("internal_no", "TEST-INTERNAL")
                .containsEntry("inspection_org", "测试检验机构")
                .containsEntry("inspection_conclusion", "测试结论")
                .containsEntry("inspection_cycle_months", 12)
                .containsEntry("next_date_manual", true)
                .containsEntry("safety_grade", "TEST")
                .containsEntry("attr_version_id", template);
        assertThat(
                        jdbc.queryForObject(
                                "select last_inspection_date from asset.special_equipment_reg where id=?",
                                LocalDate.class,
                                id))
                .isEqualTo(last);
        assertThat(
                        jdbc.queryForObject(
                                "select next_inspection_date from asset.special_equipment_reg where id=?",
                                LocalDate.class,
                                id))
                .isEqualTo(next);
        assertThat(
                        jdbc.queryForObject(
                                "select attrs->>'original' from asset.special_equipment_reg where id=?",
                                String.class,
                                id))
                .isEqualTo("登记原字段");
        assertThat(jdbc.queryForMap("select * from asset.equipment where id=?", e))
                .isEqualTo(parent);
    }

    @Test
    @DisplayName("AC-ASSET-013 同设备第二份登记被唯一约束拒绝")
    void rejectsDuplicateEquipment() {
        UUID e = equipment();
        insert(e);
        assertThatThrownBy(() -> insert(e))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ux_special_equipment_reg_equipment_id");
    }

    @Test
    @DisplayName("AC-ASSET-013 缺失设备引用被外键拒绝")
    void rejectsMissingEquipment() {
        assertThatThrownBy(() -> insert(UUID.randomUUID()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("fk_special_equipment_reg_equipment");
    }

    @Test
    @DisplayName("AC-ASSET-013 应用角色有效表权限无物理删除或清空；非厂内账号登录证据")
    void limitsRuntimeTablePrivileges() {
        for (String privilege : new String[] {"SELECT", "INSERT", "UPDATE"}) {
            assertThat(
                            jdbc.queryForObject(
                                    "select has_table_privilege('eam_app','asset.special_equipment_reg',?)",
                                    Boolean.class,
                                    privilege))
                    .isTrue();
        }
        for (String privilege : new String[] {"DELETE", "TRUNCATE"}) {
            assertThat(
                            jdbc.queryForObject(
                                    "select has_table_privilege('eam_app','asset.special_equipment_reg',?)",
                                    Boolean.class,
                                    privilege))
                    .isFalse();
        }
    }
}
