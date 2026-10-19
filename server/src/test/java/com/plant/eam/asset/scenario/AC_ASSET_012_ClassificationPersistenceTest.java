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
@DisplayName("AC-ASSET-012 分类与型号持久化前置；资产域权限待实际服务验收")
class AC_ASSET_012_ClassificationPersistenceTest extends PostgresTestSupport {
    @Autowired JdbcTemplate jdbc;

    @Test
    void schemaExists() {
        assertThat(
                        jdbc.queryForObject(
                                "select to_regclass('asset.equip_class')::text", String.class))
                .isEqualTo("asset.equip_class");
        assertThat(
                        jdbc.queryForObject(
                                "select to_regclass('asset.class_part')::text", String.class))
                .isEqualTo("asset.class_part");
        assertThat(
                        jdbc.queryForObject(
                                "select to_regclass('asset.manufacturer')::text", String.class))
                .isEqualTo("asset.manufacturer");
        assertThat(jdbc.queryForObject("select to_regclass('asset.model')::text", String.class))
                .isEqualTo("asset.model");
    }

    UUID classification() {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'测试分类','S-TEST')",
                id,
                "/" + id + "/",
                id.toString());
        return id;
    }

    UUID manufacturer() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into asset.manufacturer(id,name) values(?,?)", id, "测试制造商-" + id);
        return id;
    }

    @Test
    void preservesDisabledClassificationAndAdvancesSyncSequence() {
        UUID id = classification();
        long before =
                jdbc.queryForObject(
                        "select sync_seq from asset.equip_class where id=?", Long.class, id);
        assertThat(
                        jdbc.queryForObject(
                                "select domain_code from asset.equip_class where id=?",
                                String.class,
                                id))
                .isEqualTo("PRODUCTION");
        jdbc.update("update asset.equip_class set enabled=false,version=version+1 where id=?", id);
        assertThat(
                        jdbc.queryForObject(
                                "select sync_seq from asset.equip_class where id=?",
                                Long.class,
                                id))
                .isGreaterThan(before);
        assertThat(
                        jdbc.queryForObject(
                                "select version from asset.equip_class where id=?",
                                Integer.class,
                                id))
                .isEqualTo(1);
        denied(
                () ->
                        jdbc.update(
                                "insert into asset.equip_class(path,level,code,name,specialty_code) values(?,1,?,'重复分类','S-TEST')",
                                "/" + id + "/",
                                id.toString()),
                "23505");
    }

    @Test
    void rejectsDuplicatePartWithinClass() {
        UUID id = classification();
        jdbc.update(
                "insert into asset.class_part(class_id,code,name) values(?,'PART-TEST','测试部位')",
                id);
        denied(
                () ->
                        jdbc.update(
                                "insert into asset.class_part(class_id,code,name) values(?,'PART-TEST','重复部位')",
                                id),
                "23505");
    }

    @Test
    void rejectsDuplicateManufacturerName() {
        UUID id = manufacturer();
        denied(
                () -> jdbc.update("insert into asset.manufacturer(name) values(?)", "测试制造商-" + id),
                "23505");
    }

    @Test
    void rejectsDuplicateModelWithinManufacturer() {
        UUID maker = manufacturer();
        UUID type = classification();
        jdbc.update(
                "insert into asset.model(manufacturer_id,model_no,class_id,common_attrs) values(?,'MODEL-TEST',?,'{}'::jsonb)",
                maker,
                type);
        denied(
                () ->
                        jdbc.update(
                                "insert into asset.model(manufacturer_id,model_no,class_id) values(?,'MODEL-TEST',?)",
                                maker,
                                type),
                "23505");
    }

    @Test
    void rejectsUnknownManufacturer() {
        UUID type = classification();
        denied(
                () ->
                        jdbc.update(
                                "insert into asset.model(manufacturer_id,model_no,class_id) values(?,'MODEL-TEST',?)",
                                UUID.randomUUID(),
                                type),
                "23503");
    }

    @Test
    void rejectsArrayInsteadOfModelAttributeObject() {
        UUID maker = manufacturer();
        UUID type = classification();
        denied(
                () ->
                        jdbc.update(
                                "insert into asset.model(manufacturer_id,model_no,class_id,common_attrs) values(?,'MODEL-TEST',?,'[]'::jsonb)",
                                maker,
                                type),
                "23514");
    }

    @Test
    void runtimeRoleCannotDeleteClassification() {
        UUID id = classification();
        jdbc.execute("set local role eam_app");
        denied(() -> jdbc.update("delete from asset.equip_class where id=?", id), "42501");
    }

    @Test
    void runtimeRoleCannotTruncateModel() {
        jdbc.execute("set local role eam_app");
        denied(() -> jdbc.execute("truncate asset.model"), "42501");
    }

    static void denied(Runnable action, String sqlState) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DataAccessException.class)
                .satisfies(
                        error ->
                                assertThat(
                                                ((java.sql.SQLException)
                                                                ((DataAccessException) error)
                                                                        .getRootCause())
                                                        .getSQLState())
                                        .isEqualTo(sqlState));
    }
}
