package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-006 Q-553评估历史持久化；不代表评分/授权/接口已验收")
class AC_ASSET_006_CriticalityPersistenceTest extends PostgresTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired Clock clock;

    @Test
    @DisplayName("AC-ASSET-006 评估历史表按B01存在，不由测试创建替代表")
    void assessmentTableExists() {
        assertThat(
                        jdbc.queryForObject(
                                "select to_regclass('asset.criticality_assessment')::text",
                                String.class))
                .isEqualTo("asset.criticality_assessment");
    }

    UUID equipment() {
        UUID classification = UUID.randomUUID(), equipment = UUID.randomUUID();
        jdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'评估持久化夹具','TEST')",
                classification,
                "/" + classification + "/",
                classification.toString());
        jdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,use_status) values(?,?,?,?,'TEST','STANDBY')",
                equipment,
                "EQ"
                        + equipment
                                .toString()
                                .replace("-", "")
                                .substring(0, 7)
                                .toUpperCase(Locale.ROOT),
                "评估设备",
                classification);
        return equipment;
    }

    UUID insert(UUID equipment, String level, String snapshot, UUID assessor) {
        return jdbc.queryForObject(
                """
                insert into asset.criticality_assessment(equipment_id,s_score,e_score,p_score,m_score,f_score,
                    weighted_score,result_level,basis,model_snapshot,assessor_id,assessed_at,remark,created_by)
                values(?,1,3,5,3,1,3.50,?,'评估记录持久化测试',cast(? as jsonb),?,?,null,?) returning id
                """,
                UUID.class,
                equipment,
                level,
                snapshot,
                assessor,
                OffsetDateTime.now(clock),
                assessor);
    }

    @Test
    @DisplayName("AC-ASSET-006 每次评估独立保存原模型和分数，记录插入不隐式更新设备等级")
    void preservesIndependentSnapshotsAndParent() {
        UUID equipment = equipment(), assessor = UUID.randomUUID();
        String before =
                jdbc.queryForObject(
                        "select to_jsonb(e)::text from asset.equipment e where id=?",
                        String.class,
                        equipment);
        UUID first =
                insert(
                        equipment,
                        "A",
                        "{\"testModel\":\"original\",\"weights\":{\"s\":0.3}}",
                        assessor);
        UUID second =
                insert(
                        equipment,
                        "B",
                        "{\"testModel\":\"revised\",\"weights\":{\"s\":0.4}}",
                        assessor);
        var original =
                jdbc.queryForMap("select * from asset.criticality_assessment where id=?", first);
        assertThat(first.version()).isEqualTo(7);
        assertThat(first).isNotEqualTo(second);
        assertThat(original)
                .containsEntry("equipment_id", equipment)
                .containsEntry("assessor_id", assessor)
                .containsEntry("created_by", assessor)
                .containsEntry("version", 0)
                .containsEntry("result_level", "A");
        assertThat(original.get("weighted_score")).isEqualTo(new BigDecimal("3.50"));
        assertThat(original.get("model_snapshot").toString())
                .contains("original")
                .doesNotContain("revised");
        assertThat(original.get("assessed_at")).isNotNull();
        assertThat(original.get("created_at")).isNotNull();
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from asset.criticality_assessment where equipment_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "select to_jsonb(e)::text from asset.equipment e where id=?",
                                String.class,
                                equipment))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("AC-ASSET-006 模型可扩展分值，不在数据库复制默认1/3/5集合")
    void permitsModelDefinedScores() {
        UUID id = insert(equipment(), "C", "{}", UUID.randomUUID());
        jdbc.update("update asset.criticality_assessment set s_score=2,e_score=4 where id=?", id);
        assertThat(
                        jdbc.queryForObject(
                                "select s_score from asset.criticality_assessment where id=?",
                                Integer.class,
                                id))
                .isEqualTo(2);
        // 测试owner连接可改夹具；正式历史写路径不因此具备UPDATE权限。
    }

    @Test
    @DisplayName("AC-ASSET-006 评估不能引用不存在设备")
    void rejectsUnknownEquipment() {
        assertThatThrownBy(() -> insert(UUID.randomUUID(), "A", "{}", UUID.randomUUID()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("fk_criticality_assessment_equipment");
    }

    @Test
    @DisplayName("AC-ASSET-006 拒绝非法等级")
    void rejectsUnknownGrade() {
        UUID equipment = equipment();
        assertThatThrownBy(() -> insert(equipment, "D", "{}", UUID.randomUUID()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_criticality_assessment_level");
    }

    @Test
    @DisplayName("AC-ASSET-006 模型快照必须为对象")
    void rejectsArraySnapshot() {
        UUID equipment = equipment();
        assertThatThrownBy(() -> insert(equipment, "A", "[]", UUID.randomUUID()))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_criticality_assessment_snapshot");
    }

    @Test
    @DisplayName("AC-ASSET-006 不允许缺评估人")
    void rejectsMissingAssessor() {
        UUID equipment = equipment();
        assertThatThrownBy(() -> insert(equipment, "A", "{}", null))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("assessor_id");
    }

    @Test
    @DisplayName("AC-ASSET-006 嵌入库eam_app有效表权限仅查询/追加，非厂内账号验收")
    void runtimeTablePrivilegesAreAppendOnly() {
        for (String privilege : List.of("SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE")) {
            assertThat(
                            jdbc.queryForObject(
                                    "select has_table_privilege('eam_app','asset.criticality_assessment',?)",
                                    Boolean.class,
                                    privilege))
                    .isEqualTo(Set.of("SELECT", "INSERT").contains(privilege));
        }
    }
}
