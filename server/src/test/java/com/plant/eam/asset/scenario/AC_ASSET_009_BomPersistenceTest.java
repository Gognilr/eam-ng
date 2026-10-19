package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-009 Q-556供后续部件/维修关联的BOM持久化；非工单联调验收")
class AC_ASSET_009_BomPersistenceTest extends PostgresTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired Clock clock;

    @Test
    @DisplayName("AC-ASSET-009 BOM表由实际迁移提供")
    void bomTableExists() {
        assertThat(
                        jdbc.queryForObject(
                                "select to_regclass('asset.equipment_bom')::text", String.class))
                .isEqualTo("asset.equipment_bom");
    }

    record Parents(UUID equipment, UUID model) {}

    Parents parents() {
        UUID c = UUID.randomUUID(),
                m = UUID.randomUUID(),
                model = UUID.randomUUID(),
                e = UUID.randomUUID();
        jdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'BOM持久化分类','TEST')",
                c,
                "/" + c + "/",
                c.toString());
        jdbc.update("insert into asset.manufacturer(id,name) values(?,?)", m, "BOM测试制造商-" + m);
        jdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id) values(?,?,?,?)",
                model,
                m,
                model.toString(),
                c);
        jdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,use_status,model_id) values(?,?,'BOM测试设备',?,'TEST','STANDBY',?)",
                e,
                "EQ" + e.toString().replace("-", "").substring(0, 7).toUpperCase(Locale.ROOT),
                c,
                model);
        return new Parents(e, model);
    }

    UUID insert(UUID equipment, UUID model) {
        return jdbc.queryForObject(
                "insert into asset.equipment_bom(equipment_id,model_id,part_name,u8_inv_code) values(?,?,'测试轴承','TEST-INVENTORY') returning id",
                UUID.class,
                equipment,
                model);
    }

    @Test
    @DisplayName("AC-ASSET-009 设备与型号BOM分别归属，模型行不自动复制到设备")
    void keepsDistinctOwnersAndDefaults() {
        var p = parents();
        UUID e = insert(p.equipment(), null), m = insert(null, p.model());
        assertThat(e.version()).isEqualTo(7);
        assertThat(m).isNotEqualTo(e);
        var row = jdbc.queryForMap("select * from asset.equipment_bom where id=?", e);
        assertThat(row)
                .containsEntry("equipment_id", p.equipment())
                .containsEntry("model_id", null)
                .containsEntry("key_spare", false)
                .containsEntry("sort", 0)
                .containsEntry("version", 0)
                .containsEntry("qty", null)
                .containsEntry("min_stock_qty", null)
                .containsEntry("deleted_at", null);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from asset.equipment_bom where equipment_id=?",
                                Integer.class,
                                p.equipment()))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from asset.equipment_bom where model_id=?",
                                Integer.class,
                                p.model()))
                .isEqualTo(1);
        jdbc.update(
                "update asset.equipment_bom set qty=12.3456,min_stock_qty=2.1234 where id=?", e);
        assertThat(
                        jdbc.queryForObject(
                                "select qty from asset.equipment_bom where id=?",
                                BigDecimal.class,
                                e))
                .isEqualTo(new BigDecimal("12.3456"));
        assertThat(
                        jdbc.queryForObject(
                                "select min_stock_qty from asset.equipment_bom where id=?",
                                BigDecimal.class,
                                e))
                .isEqualTo(new BigDecimal("2.1234"));
    }

    @Test
    @DisplayName("AC-ASSET-009 不允许两个归属都为空")
    void rejectsMissingOwner() {
        assertThatThrownBy(() -> insert(null, null))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_equipment_bom_owner");
    }

    @Test
    @DisplayName("AC-ASSET-009 不允许同时归属设备和型号")
    void rejectsTwoOwners() {
        var p = parents();
        assertThatThrownBy(() -> insert(p.equipment(), p.model()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_equipment_bom_owner");
    }

    @Test
    @DisplayName("AC-ASSET-009 设备归属引用真实存在的父")
    void rejectsUnknownEquipment() {
        assertThatThrownBy(() -> insert(UUID.randomUUID(), null))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("fk_equipment_bom_equipment");
    }

    @Test
    @DisplayName("AC-ASSET-009 型号归属引用真实存在的父")
    void rejectsUnknownModel() {
        assertThatThrownBy(() -> insert(null, UUID.randomUUID()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("fk_equipment_bom_model");
    }

    @Test
    @DisplayName("AC-ASSET-009 软删除保留部件/数量/引用，原记录仍存在")
    void retainsDeletedRow() {
        var p = parents();
        UUID id = insert(p.equipment(), null), actor = UUID.randomUUID();
        var before =
                jdbc.queryForMap(
                        "select equipment_id,model_id,part_name,u8_inv_code,qty,min_stock_qty from asset.equipment_bom where id=?",
                        id);
        jdbc.update(
                "update asset.equipment_bom set deleted_at=?,deleted_by=?,delete_reason='测试保留',version=version+1 where id=?",
                OffsetDateTime.now(clock),
                actor,
                id);
        assertThat(
                        jdbc.queryForMap(
                                "select equipment_id,model_id,part_name,u8_inv_code,qty,min_stock_qty from asset.equipment_bom where id=?",
                                id))
                .isEqualTo(before);
        assertThat(
                        jdbc.queryForObject(
                                "select deleted_by from asset.equipment_bom where id=?",
                                UUID.class,
                                id))
                .isEqualTo(actor);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from asset.equipment_bom where id=? and deleted_at is null",
                                Integer.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-009 不接受缺操作者/原因的半截删除回执")
    void rejectsIncompleteDeletionReceipt() {
        var p = parents();
        UUID id = insert(p.equipment(), null);
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update asset.equipment_bom set deleted_at=? where id=?",
                                        OffsetDateTime.now(clock),
                                        id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_equipment_bom_deletion");
    }

    @Test
    @DisplayName("AC-ASSET-009 嵌入库运行角色可维护但不能物理删除或清空BOM")
    void runtimeRoleCannotDeleteBusinessRows() {
        for (String permission : List.of("SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE"))
            assertThat(
                            jdbc.queryForObject(
                                    "select has_table_privilege('eam_app','asset.equipment_bom',?)",
                                    Boolean.class,
                                    permission))
                    .isEqualTo(Set.of("SELECT", "INSERT", "UPDATE").contains(permission));
    }

    @Test
    @DisplayName("AC-ASSET-009 Q-558已确认用量非负，拒绝负数")
    void rejectsNegativeQuantity() {
        var p = parents();
        UUID id = insert(p.equipment(), null);
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update asset.equipment_bom set qty=-0.0001 where id=?",
                                        id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_equipment_bom_nonnegative");
    }

    @Test
    @DisplayName("AC-ASSET-009 Q-558已确认最低储备量非负，拒绝负数")
    void rejectsNegativeMinimum() {
        var p = parents();
        UUID id = insert(null, p.model());
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update asset.equipment_bom set min_stock_qty=-0.0001 where id=?",
                                        id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_equipment_bom_nonnegative");
    }

    @Test
    @DisplayName("AC-ASSET-009 Q-558允许两数量的零值和空值，保持四位存储精度")
    void permitsZeroAndUnknownQuantities() {
        var p = parents();
        UUID id = insert(p.equipment(), null);
        jdbc.update("update asset.equipment_bom set qty=0,min_stock_qty=0 where id=?", id);
        assertThat(
                        jdbc.queryForObject(
                                "select qty from asset.equipment_bom where id=?",
                                BigDecimal.class,
                                id))
                .isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(
                        jdbc.queryForObject(
                                "select min_stock_qty from asset.equipment_bom where id=?",
                                BigDecimal.class,
                                id))
                .isEqualByComparingTo(BigDecimal.ZERO);
        jdbc.update("update asset.equipment_bom set qty=null,min_stock_qty=null where id=?", id);
        assertThat(
                        jdbc.queryForMap(
                                "select qty,min_stock_qty from asset.equipment_bom where id=?", id))
                .containsEntry("qty", null)
                .containsEntry("min_stock_qty", null);
    }
}
