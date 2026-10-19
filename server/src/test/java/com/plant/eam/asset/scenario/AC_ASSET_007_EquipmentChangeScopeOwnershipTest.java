package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.security.*;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-007 Q-565范围归属SPI；非授权查询/审批执行验收")
class AC_ASSET_007_EquipmentChangeScopeOwnershipTest extends PostgresTestSupport {
    @Autowired List<DocScopeApi> owners;
    @Autowired List<EamModule> modules;
    @Autowired JdbcTemplate jdbc;

    UUID organization() {
        UUID id = UUID.randomUUID();
        String code = id.toString().replace("-", "");
        jdbc.update("insert into sys.org_type(code,name) values(?,'申请归属测试类型')", code);
        jdbc.update(
                "insert into sys.org_unit(id,path,depth,code,name,type_code) values(?,?,1,?,'申请归属测试组织',?)",
                id,
                "/" + id + "/",
                code,
                code);
        return id;
    }

    DocScopeApi owner() {
        var matching = owners.stream().filter(o -> "EQUIP_CHANGE".equals(o.docType())).toList();
        assertThat(matching).hasSize(1);
        return matching.getFirst();
    }

    @Test
    @DisplayName("AC-ASSET-007 真实容器恰有一个变动申请范围拥有方")
    void providesUniqueScopeOwner() {
        assertThat(owner()).isNotNull();
    }

    @Test
    @DisplayName("AC-ASSET-007 缺ID和缺申请返回空，不能回退父设备范围")
    void keepsMissingScopeEmpty() {
        assertThat(owner().scopeOf(null)).isEmpty();
        assertThat(owner().scopeOf(UUID.randomUUID())).isEmpty();
    }

    @Test
    @DisplayName("AC-ASSET-007 单据类型明确原属地/专业/资产域快照及已有编号规则")
    void registersSnapshotMetadata() {
        var asset = modules.stream().filter(m -> "asset".equals(m.code())).toList();
        assertThat(asset).hasSize(1);
        var definitions =
                asset.getFirst().docTypes().stream()
                        .filter(d -> "EQUIP_CHANGE".equals(d.code()))
                        .toList();
        assertThat(definitions).hasSize(1);
        var d = definitions.getFirst();
        assertThat(d.table()).isEqualTo("asset.equipment_change");
        assertThat(d.scopeOrgFields()).containsExactly("owner_org_id");
        assertThat(d.specialtyField()).isEqualTo("specialty_code");
        assertThat(d.domainField()).isEqualTo("domain_code");
        assertThat(d.defaultNumberRule()).isEqualTo("EQUIP_CHANGE");
        assertThat(d.routeTemplate()).isEqualTo("/asset/changes/{id}");
    }

    @Test
    @DisplayName("AC-ASSET-007 父设备归属后来变化不改历史申请三维范围")
    void preservesApplicationScopeSnapshot() {
        UUID c = UUID.randomUUID(), e = UUID.randomUUID(), org = organization();
        jdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'申请归属分类','TEST')",
                c,
                "/" + c + "/",
                c.toString());
        jdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,use_status,owner_org_id,domain_code) values(?,?,'归属测试设备',?,'CURRENT','STANDBY',?,'CURRENT')",
                e,
                "EQ" + e.toString().replace("-", "").substring(0, 7).toUpperCase(Locale.ROOT),
                c,
                organization());
        UUID id =
                jdbc.queryForObject(
                        "insert into asset.equipment_change(doc_no,change_type,equipment_id,equipment_code,equipment_name,owner_org_id,specialty_code,domain_code,reason,applicant_id,applicant_name,applicant_org_id) values(?,'TRANSFER',?,'EQ0000001','原设备',?,'SAVED-S','SAVED-D','测试原因',?,'测试申请人',?) returning id",
                        UUID.class,
                        UUID.randomUUID().toString(),
                        e,
                        org,
                        UUID.randomUUID(),
                        UUID.randomUUID());
        var expected = new DocumentScope(Set.of(org), "SAVED-S", "SAVED-D", true, true, true);
        assertThat(owner().scopeOf(id)).contains(expected);
        jdbc.update(
                "update asset.equipment set owner_org_id=?,specialty_code='LATER',domain_code='LATER' where id=?",
                organization(),
                e);
        assertThat(owner().scopeOf(id)).contains(expected);
    }
}
