package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 设备持久化与位置占用约束；不代替安装动作和范围验收")
class AC_ASSET_003_EquipmentPersistenceTest extends PostgresTestSupport {
    @Autowired JdbcTemplate jdbc;

    @Test
    void equipmentAndHistoryTablesExist() {
        for (String table :
                new String[] {
                    "asset.equipment",
                    "asset.equipment_sub_row",
                    "asset.install_hist",
                    "asset.equipment_event"
                }) {
            assertThat(jdbc.queryForObject("select to_regclass(?)::text", String.class, table))
                    .isEqualTo(table);
        }
    }

    UUID classification() {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'设备持久化测试分类','TEST')",
                id,
                "/" + id + "/",
                id.toString());
        return id;
    }

    UUID location() {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,tag_no,name) values(?,?,1,'TAG',?,?,'测试安装位置')",
                id,
                "/" + id + "/",
                id.toString().substring(0, 20),
                "T-" + id.toString().substring(0, 8).toUpperCase());
        return id;
    }

    UUID equipment(UUID classId, UUID locationId, String code) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,location_id,use_status) values(?,?,'测试设备',?,'TEST',?,'STANDBY')",
                id,
                code,
                classId,
                locationId);
        return id;
    }

    @Test
    void occupiedLocationRejectsSecondEquipment() {
        UUID classId = classification(), locationId = location();
        equipment(classId, locationId, "EQ0000001");
        assertThatThrownBy(() -> equipment(classId, locationId, "EQ0000002"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ux_equipment_location");
    }

    @Test
    void detachedEquipmentCanCoexistAndSyncSequenceAdvances() {
        UUID classId = classification();
        UUID first = equipment(classId, null, "EQ0000001");
        equipment(classId, null, "EQ0000002");
        long before =
                jdbc.queryForObject(
                        "select sync_seq from asset.equipment where id=?", Long.class, first);
        jdbc.update(
                "update asset.equipment set use_status='IDLE',version=version+1 where id=?", first);
        assertThat(
                        jdbc.queryForObject(
                                "select sync_seq from asset.equipment where id=?",
                                Long.class,
                                first))
                .isGreaterThan(before);
        assertThat(
                        jdbc.queryForObject(
                                "select tech_status from asset.equipment where id=?",
                                String.class,
                                first))
                .isEqualTo("GOOD");
        assertThat(
                        jdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                first))
                .isEqualTo(1);
    }

    @Test
    void equipmentCodeCannotBeReused() {
        UUID classId = classification();
        equipment(classId, null, "EQ0000001");
        assertThatThrownBy(() -> equipment(classId, null, "EQ0000001"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ux_equipment_code");
    }

    UUID manufacturer() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into asset.manufacturer(id,name) values(?,?)", id, "测试制造商-" + id);
        return id;
    }

    UUID model(UUID manufacturerId, UUID classId) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id) values(?,?,?,?)",
                id,
                manufacturerId,
                id.toString(),
                classId);
        return id;
    }

    @Test
    void serialNumberIsUniqueWithinManufacturerAndModel() {
        UUID classId = classification(), manufacturerId = manufacturer();
        UUID modelId = model(manufacturerId, classId);
        UUID first = equipment(classId, null, "EQ0000001");
        UUID second = equipment(classId, null, "EQ0000002");
        jdbc.update(
                "update asset.equipment set manufacturer_id=?,model_id=?,serial_no='SN-1' where id=?",
                manufacturerId,
                modelId,
                first);
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update asset.equipment set manufacturer_id=?,model_id=?,serial_no='SN-1' where id=?",
                                        manufacturerId,
                                        modelId,
                                        second))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ux_equipment_serial");
    }

    @Test
    void serialNumberCanBeReusedForAnotherModelOrIncompleteIdentity() {
        UUID classId = classification(), manufacturerId = manufacturer();
        UUID firstModel = model(manufacturerId, classId),
                secondModel = model(manufacturerId, classId);
        UUID first = equipment(classId, null, "EQ0000001");
        UUID second = equipment(classId, null, "EQ0000002");
        UUID third = equipment(classId, null, "EQ0000003");
        UUID fourth = equipment(classId, null, "EQ0000004");
        jdbc.update(
                "update asset.equipment set manufacturer_id=?,model_id=?,serial_no='SN-1' where id=?",
                manufacturerId,
                firstModel,
                first);
        jdbc.update(
                "update asset.equipment set manufacturer_id=?,model_id=?,serial_no='SN-1' where id=?",
                manufacturerId,
                secondModel,
                second);
        jdbc.update("update asset.equipment set serial_no='SN-1' where id in (?,?)", third, fourth);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from asset.equipment where serial_no='SN-1'",
                                Long.class))
                .isEqualTo(4);
    }

    @Test
    void useStatusAndTechnicalStatusAreIndependent() {
        UUID id = equipment(classification(), null, "EQ0000001");
        for (String use :
                new String[] {
                    "RUNNING",
                    "STANDBY",
                    "UNDER_REPAIR",
                    "OUTSOURCED",
                    "IDLE",
                    "SEALED",
                    "PENDING_SCRAP",
                    "SCRAPPED"
                }) {
            for (String technical : new String[] {"GOOD", "DEFECTIVE", "BAD"}) {
                jdbc.update(
                        "update asset.equipment set use_status=?,tech_status=? where id=?",
                        use,
                        technical,
                        id);
                assertThat(
                                jdbc.queryForObject(
                                        "select use_status || ':' || tech_status from asset.equipment where id=?",
                                        String.class,
                                        id))
                        .isEqualTo(use + ":" + technical);
            }
        }
    }

    @Test
    void unknownUseStatusIsRejected() {
        UUID id = equipment(classification(), null, "EQ0000001");
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update asset.equipment set use_status='UNKNOWN' where id=?",
                                        id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_equipment_use_status");
    }

    @Test
    void unknownTechnicalStatusIsRejected() {
        UUID id = equipment(classification(), null, "EQ0000001");
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "update asset.equipment set tech_status='UNKNOWN' where id=?",
                                        id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_equipment_tech_status");
    }

    @Test
    void referencedEquipmentAndHistoryAreRetained() {
        UUID classId = classification(), locationId = location();
        UUID id = equipment(classId, locationId, "EQ0000001");
        UUID history =
                jdbc.queryForObject(
                        "insert into asset.install_hist(equipment_id,location_id,installed_at) values(?,?,current_timestamp) returning id",
                        UUID.class,
                        id,
                        locationId);
        jdbc.update(
                "update asset.install_hist set removed_at=installed_at + interval '1 hour' where id=?",
                history);
        jdbc.update(
                "update asset.equipment set location_id=null,use_status='SEALED' where id=?", id);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from asset.install_hist where equipment_id=? and removed_at is not null",
                                Long.class,
                                id))
                .isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("delete from asset.equipment where id=?", id))
                .isInstanceOf(DataAccessException.class);
    }
}
