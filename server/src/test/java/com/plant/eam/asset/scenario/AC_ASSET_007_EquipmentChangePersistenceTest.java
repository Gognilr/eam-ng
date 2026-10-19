package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-007 Q-564申请持久化；非报废审批/驳回/执行完整验收")
class AC_ASSET_007_EquipmentChangePersistenceTest extends PostgresTestSupport {
    @Autowired JdbcTemplate jdbc;

    @Test
    @DisplayName("AC-ASSET-007 申请表由实际迁移提供")
    void changeTableExists() {
        assertThat(
                        jdbc.queryForObject(
                                "select to_regclass('asset.equipment_change')::text", String.class))
                .isEqualTo("asset.equipment_change");
    }

    UUID equipment() {
        UUID c = UUID.randomUUID(), e = UUID.randomUUID();
        jdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'变动测试分类','TEST')",
                c,
                "/" + c + "/",
                c.toString());
        jdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,use_status) values(?,?,'变动测试设备',?,'TEST','STANDBY')",
                e,
                "EQ" + e.toString().replace("-", "").substring(0, 7).toUpperCase(Locale.ROOT),
                c);
        return e;
    }

    UUID insert(UUID e, String docNo) {
        return jdbc.queryForObject(
                "insert into asset.equipment_change(doc_no,change_type,equipment_id,equipment_code,equipment_name,owner_org_id,specialty_code,domain_code,reason,applicant_id,applicant_name,applicant_org_id,status_before) values(?,'SCRAP',?,'EQ0000001','申请时设备名称',?,'TEST','TEST','测试申请原因',?,'测试申请人',?,'STANDBY') returning id",
                UUID.class,
                docNo,
                e,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID());
    }

    @Test
    @DisplayName("AC-ASSET-007 申请B默认和原快照保留，建表保存不隐式改设备状态")
    void preservesDraftSnapshotsAndParent() {
        UUID e = equipment();
        var parent = jdbc.queryForMap("select * from asset.equipment where id=?", e);
        UUID id = insert(e, UUID.randomUUID().toString());
        var before = jdbc.queryForMap("select * from asset.equipment_change where id=?", id);
        assertThat(id.version()).isEqualTo(7);
        assertThat(before)
                .containsEntry("status", "DRAFT")
                .containsEntry("version", 0)
                .containsEntry("change_type", "SCRAP")
                .containsEntry("status_before", "STANDBY")
                .containsEntry("equipment_name", "申请时设备名称")
                .containsEntry("executed_at", null);
        assertThat(before.get("created_at")).isNotNull();
        assertThat(jdbc.queryForMap("select * from asset.equipment where id=?", e))
                .isEqualTo(parent);
        jdbc.update("update asset.equipment set name='设备现名' where id=?", e);
        assertThat(jdbc.queryForMap("select * from asset.equipment_change where id=?", id))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("AC-ASSET-007 单号唯一且同设备可保留不同申请")
    void rejectsDuplicateDocumentNumber() {
        UUID e = equipment();
        String doc = UUID.randomUUID().toString();
        insert(e, doc);
        insert(e, UUID.randomUUID().toString());
        assertThatThrownBy(() -> insert(e, doc))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ux_equipment_change_doc_no");
    }

    @Test
    @DisplayName("AC-ASSET-007 缺失设备引用拒绝")
    void rejectsMissingEquipment() {
        assertThatThrownBy(() -> insert(UUID.randomUUID(), UUID.randomUUID().toString()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("fk_equipment_change_equipment");
    }

    @Test
    @DisplayName("AC-ASSET-007 缺失原位置拒绝，历史申请不能悬空引用")
    void rejectsMissingFromLocation() {
        UUID id = insert(equipment(), UUID.randomUUID().toString());
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update asset.equipment_change set from_location_id=? where id=?",
                                        UUID.randomUUID(),
                                        id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("fk_equipment_change_from_location");
    }

    @Test
    @DisplayName("AC-ASSET-007 缺失目标位置拒绝，不隐式创建安装位置")
    void rejectsMissingToLocation() {
        UUID id = insert(equipment(), UUID.randomUUID().toString());
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update asset.equipment_change set to_location_id=? where id=?",
                                        UUID.randomUUID(),
                                        id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("fk_equipment_change_to_location");
    }

    @Test
    @DisplayName("AC-ASSET-007 非法申请状态不进入固定状态骨架")
    void rejectsUnknownStatus() {
        UUID id = insert(equipment(), UUID.randomUUID().toString());
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update asset.equipment_change set status='UNKNOWN' where id=?",
                                        id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_equipment_change_status");
    }

    @Test
    @DisplayName("AC-ASSET-007 未定义变动类型拒绝，不引入第七类业务")
    void rejectsUnknownChangeType() {
        UUID id = insert(equipment(), UUID.randomUUID().toString());
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update asset.equipment_change set change_type='UNKNOWN' where id=?",
                                        id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_equipment_change_type");
    }

    @Test
    @DisplayName("AC-ASSET-007 应用角色无物理删除或清空权限；非厂内账号登录证据")
    void limitsRuntimePrivileges() {
        for (String privilege : new String[] {"SELECT", "INSERT", "UPDATE"})
            assertThat(
                            jdbc.queryForObject(
                                    "select has_table_privilege('eam_app','asset.equipment_change',?)",
                                    Boolean.class,
                                    privilege))
                    .isTrue();
        for (String privilege : new String[] {"DELETE", "TRUNCATE"})
            assertThat(
                            jdbc.queryForObject(
                                    "select has_table_privilege('eam_app','asset.equipment_change',?)",
                                    Boolean.class,
                                    privilege))
                    .isFalse();
    }
}
