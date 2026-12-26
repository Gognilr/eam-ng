package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.asset.api.EquipmentUpdateRequest;
import com.plant.eam.asset.app.EquipmentUpdateService;
import com.plant.eam.asset.support.EquipmentReviewSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.*;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@DemoIntegrationTest
@DisplayName("AC-ASSET-001 Q-539普通设备PUT，真实IAM/HTTP/嵌入PG")
abstract class EquipmentUpdateFixture extends EquipmentReviewSupport {
    @Autowired EquipmentUpdateService updates;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ObjectMapper json;
    MockHttpSession session;
    UUID equipment,
            role,
            leaf,
            newLeaf,
            maker,
            newMaker,
            model,
            newModel,
            oldVersion,
            currentVersion,
            newVersion,
            oldTarget;
    String domain, specialty;
    static final AtomicInteger sequence = new AtomicInteger(9400000);

    void fixture() throws Exception {
        fixture(false);
    }

    void fixture(boolean view) throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        domain = "D" + UUID.randomUUID().toString().substring(0, 8);
        specialty = "S" + UUID.randomUUID().toString().substring(0, 8);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                role);
        if (view)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                    role);
        for (String type : List.of("EQUIPMENT", "ASSET_CLASS"))
            authzJdbc.update(
                    "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,cast(? as varchar(40)[]),'ALL','SPECIFIED',cast(? as varchar(32)[]),'SPECIFIED',cast(? as varchar(32)[]),0)",
                    UUID.randomUUID(),
                    role,
                    "EQUIPMENT".equals(type) ? "WRITE" : "READ",
                    "{" + type + "}",
                    "{" + specialty + "}",
                    "{" + domain + "}");
        authzJdbc.update("insert into asset.asset_domain(code,name) values(?,'PUT测试域')", domain);
        authzJdbc.update(
                "insert into sys.cfg_dict_item(type_code,code,name) values('SPECIALTY',?,'PUT测试专业')",
                specialty);
        UUID root = UUID.randomUUID(), middle = UUID.randomUUID();
        leaf = UUID.randomUUID();
        newLeaf = UUID.randomUUID();
        UUID parent = null;
        String path = "/";
        int level = 0;
        for (UUID id : List.of(root, middle, leaf)) {
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'PUT分类',?,?)",
                    id,
                    parent,
                    path,
                    ++level,
                    id.toString(),
                    domain,
                    specialty);
            parent = id;
        }
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,3,?,'PUT新子类',?,?)",
                newLeaf,
                middle,
                "/" + root + "/" + middle + "/" + newLeaf + "/",
                newLeaf.toString(),
                domain,
                specialty);
        maker = UUID.randomUUID();
        newMaker = UUID.randomUUID();
        model = UUID.randomUUID();
        newModel = UUID.randomUUID();
        for (UUID id : List.of(maker, newMaker))
            authzJdbc.update(
                    "insert into asset.manufacturer(id,name) values(?,?)", id, id.toString());
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id,common_attrs) values(?,?,?,?,'{\"mustNotMerge\":99}'::jsonb),(?,?,?,?,'{\"mustNotMerge\":99}'::jsonb)",
                model,
                maker,
                model.toString(),
                leaf,
                newModel,
                newMaker,
                newModel.toString(),
                newLeaf);
        UUID oldTemplate = UUID.randomUUID(), newTemplate = UUID.randomUUID();
        oldVersion = UUID.randomUUID();
        currentVersion = UUID.randomUUID();
        newVersion = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref) values(?,?,'PUT旧模板','EQUIP_CLASS',?),(?,?,'PUT新模板','EQUIP_CLASS',?)",
                oldTemplate,
                oldTemplate.toString(),
                leaf.toString(),
                newTemplate,
                newTemplate.toString(),
                newLeaf.toString());
        String definition =
                "{\"fields\":[{\"code\":\"label\",\"name\":\"说明\",\"type\":\"TEXT\",\"required\":true},{\"code\":\"linked\",\"name\":\"关联设备\",\"type\":\"REF_EQUIPMENT\"},{\"code\":\"files\",\"name\":\"文件\",\"type\":\"FILE\"}],\"subtables\":[],\"recordTypes\":[]}";
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb)),(?,?,2,'PUBLISHED',cast(? as jsonb)),(?,?,1,'PUBLISHED',cast(? as jsonb))",
                oldVersion,
                oldTemplate,
                definition,
                currentVersion,
                oldTemplate,
                definition,
                newVersion,
                newTemplate,
                definition);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?",
                currentVersion,
                oldTemplate);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?",
                newVersion,
                newTemplate);
        equipment = UUID.randomUUID();
        oldTarget = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,manufacturer_id,model_id,use_status,attrs,attr_version_id,criticality,usage_blocked,usage_block_reason,remark) values(?,?,'原设备',?,?,?,?,?,'RUNNING',cast(? as jsonb),?,'A',true,'原监管禁用','原备注')",
                equipment,
                code(),
                leaf,
                specialty,
                domain,
                maker,
                model,
                "{\"label\":\"旧参数\",\"linked\":\"" + oldTarget + "\"}",
                oldVersion);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'旧停用引用',?,?,'OTHER','IDLE')",
                oldTarget,
                code(),
                leaf,
                specialty);
        authzJdbc.update(
                "insert into asset.equipment_sub_row(equipment_id,subtable_code,row_no,data,attr_version_id) values(?,'LEGACY',1,'{\"retained\":true}'::jsonb,?)",
                equipment,
                oldVersion);
        authzJdbc.update(
                "insert into asset.equipment_event(equipment_id,event_type,occurred_at,title) values(?,'CUSTOM','2026-10-01T00:00:00Z','原履历')",
                equipment);
        session = login(users.authorUsername(), users.authorPassword());
    }

    String code() {
        return String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    ResultActions approvedSave(String body) throws Exception {
        confirmReview(submitMaster(session, equipment, body));
        return save(body);
    }

    ResultActions save(String body) throws Exception {
        return mockMvc.perform(
                put("/api/v1/asset/equipments/{id}", equipment)
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body));
    }
}

@DemoIntegrationTest
@DisplayName("AC-ASSET-001 Q-539普通设备PUT，真实IAM/HTTP/嵌入PG")
class AC_ASSET_001_EquipmentUpdateHttpTest extends EquipmentUpdateFixture {
    @Test
    @DisplayName("AC-SRCH-002 设备名称随 PUT 同步索引，业务回滚时不暴露未提交的名称")
    void updatesIndexInSameTransaction() throws Exception {
        fixture(true);
        save("{\"version\":0,\"name\":\"已改名\"}").andExpect(status().isOk());
        String query =
                "select title from sys.srch_doc where doc_type='EQUIPMENT' and doc_id=? and enabled";
        assertThat(authzJdbc.queryForObject(query, String.class, equipment)).isEqualTo("已改名");
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        var request =
                json.readValue("{\"version\":1,\"name\":\"不应生效\"}", EquipmentUpdateRequest.class);
        new TransactionTemplate(transactions)
                .executeWithoutResult(
                        tx -> {
                            updates.update(equipment, request);
                            assertThat(authzJdbc.queryForObject(query, String.class, equipment))
                                    .isEqualTo("不应生效");
                            tx.setRollbackOnly();
                        });
        assertThat(authzJdbc.queryForObject(query, String.class, equipment)).isEqualTo("已改名");
    }

    @Test
    @DisplayName("AC-ASSET-001 仅设备edit的名称/备注PUT真实提交，保留原参数版本及系统字段和历史")
    void updatesMasterFieldsWithoutDirectoryOrViewPermission() throws Exception {
        fixture();
        // 历史模板记录数值以 PostgreSQL 的原始小数及标度保存，不能经浮点序列化再落库。
        authzJdbc.update(
                "update asset.equipment set attrs=attrs || cast(? as jsonb) where id=?",
                "{\"pressure\":12.3456789012345678900,\"factor\":12.3400}",
                equipment);
        String originalParameters =
                authzJdbc.queryForObject(
                        "select attrs::text from asset.equipment where id=?",
                        String.class,
                        equipment);
        var response =
                mockMvc.perform(
                                put("/api/v1/asset/equipments/{id}", equipment)
                                        .session(session)
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                "{\"version\":0,\"name\":\"新设备\",\"remark\":null}"))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(response.getResponse().getContentAsString())
                .contains(equipment.toString())
                .contains("\"version\":1");
        var row =
                authzJdbc.queryForMap(
                        "select name,remark,version,use_status,criticality,usage_blocked,usage_block_reason,attr_version_id from asset.equipment where id=?",
                        equipment);
        assertThat(row.get("name")).isEqualTo("新设备");
        assertThat(row.get("remark")).isNull();
        assertThat(row.get("version")).isEqualTo(1);
        assertThat(row.get("use_status")).isEqualTo("RUNNING");
        assertThat(row.get("criticality")).isEqualTo("A");
        assertThat(row.get("usage_blocked")).isEqualTo(true);
        assertThat(row.get("usage_block_reason")).isEqualTo("原监管禁用");
        assertThat(row.get("attr_version_id")).isEqualTo(oldVersion);
        assertThat(
                        authzJdbc.queryForObject(
                                "select attrs::text from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo(originalParameters)
                .contains("12.3456789012345678900", "12.3400");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_change_log where entity_type='EQUIPMENT' and entity_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and category='BUSINESS'",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_row where equipment_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select title from asset.equipment_event where equipment_id=?",
                                String.class,
                                equipment))
                .isEqualTo("原履历");
    }

    @Test
    @DisplayName("AC-ASSET-001 换子类/制造商/型号按新模板保存，原同字段类型值引用及旧子表/履历保留")
    void changesClassificationWithTrustedOldReferenceProof() throws Exception {
        fixture();
        approvedSave(
                        "{\"version\":0,\"classId\":\""
                                + newLeaf
                                + "\",\"manufacturerId\":\""
                                + newMaker
                                + "\",\"modelId\":\""
                                + newModel
                                + "\",\"attrs\":{\"label\":\"新参数\",\"linked\":\""
                                + oldTarget
                                + "\"},\"attrVersionId\":\""
                                + newVersion
                                + "\"}")
                .andExpect(status().isOk());
        var row =
                authzJdbc.queryForMap(
                        "select class_id,manufacturer_id,model_id,attrs::text as attrs,attr_version_id,criticality,version from asset.equipment where id=?",
                        equipment);
        assertThat(row.get("class_id")).isEqualTo(newLeaf);
        assertThat(row.get("manufacturer_id")).isEqualTo(newMaker);
        assertThat(row.get("model_id")).isEqualTo(newModel);
        assertThat(row.get("attr_version_id")).isEqualTo(newVersion);
        assertThat(row.get("criticality")).isEqualTo("A");
        assertThat(row.get("version")).isEqualTo(1);
        assertThat(row.get("attrs").toString())
                .contains(oldTarget.toString())
                .doesNotContain("mustNotMerge");
        var diff =
                json.readTree(
                        authzJdbc.queryForObject(
                                "select diff::text from sys.aud_change_log where entity_type='EQUIPMENT' and entity_id=?",
                                String.class,
                                equipment));
        assertThat(diff.toString())
                .contains(
                        oldVersion.toString(),
                        newVersion.toString(),
                        leaf.toString(),
                        newLeaf.toString());
        assertThat(
                        authzJdbc.queryForObject(
                                "select attr_version_id from asset.equipment_sub_row where equipment_id=?",
                                UUID.class,
                                equipment))
                .isEqualTo(oldVersion);
        assertThat(
                        authzJdbc.queryForObject(
                                "select title from asset.equipment_event where equipment_id=?",
                                String.class,
                                equipment))
                .isEqualTo("原履历");
    }

    @Test
    @DisplayName("AC-ASSET-001 非法结构/系统字段/原JSON版本计数类型全部400且无写入")
    void rejectsUnsupportedOrMalformedInput() throws Exception {
        fixture();
        for (String body :
                List.of(
                        "{}",
                        "{\"version\":0}",
                        "{\"version\":\"0\",\"remark\":\"x\"}",
                        "{\"version\":0.0,\"remark\":\"x\"}",
                        "{\"version\":0,\"name\":null}",
                        "{\"version\":0,\"specialEquipment\":null}",
                        "{\"version\":0,\"specialEquipment\":\"true\"}",
                        "{\"version\":0,\"dynamicSealCount\":1.0}",
                        "{\"version\":0,\"staticSealCount\":-1}",
                        "{\"version\":0,\"attrs\":null}",
                        "{\"version\":0,\"useStatus\":\"STANDBY\"}",
                        "{\"version\":0,\"ownerOrgId\":null}",
                        "{\"version\":0,\"criticality\":\"B\"}",
                        "{\"version\":0,\"domainCode\":\"OTHER\"}"))
            save(body).andExpect(status().isBadRequest());
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-001 完整参数必填422，过期父/模板409，换类缺完整参数与独立版本改挂400")
    void validatesCompleteCurrentParameters() throws Exception {
        fixture();
        save("{\"version\":0,\"attrs\":{},\"attrVersionId\":\"" + currentVersion + "\"}")
                .andExpect(status().isUnprocessableEntity());
        save("{\"version\":1,\"remark\":\"x\"}").andExpect(status().isConflict());
        save("{\"version\":0,\"attrs\":{\"label\":\"x\"},\"attrVersionId\":\"" + oldVersion + "\"}")
                .andExpect(status().isConflict());
        save("{\"version\":0,\"classId\":\"" + newLeaf + "\"}").andExpect(status().isBadRequest());
        save("{\"version\":0,\"attrVersionId\":\"" + currentVersion + "\"}")
                .andExpect(status().isBadRequest());
        unchanged();
    }

    @ParameterizedTest
    @ValueSource(strings = {"NO_EDIT", "READ_ONLY", "OUTSIDE"})
    @DisplayName("AC-ASSET-001 缺edit403，只有READ或父范围外404")
    void enforcesWriteScopeAndPermission(String kind) throws Exception {
        fixture();
        if ("NO_EDIT".equals(kind))
            authzJdbc.update(
                    "delete from sys.auth_role_permission where role_id=? and permission_code='asset:equipment:edit'",
                    role);
        if ("READ_ONLY".equals(kind))
            authzJdbc.update(
                    "update sys.auth_scope_rule set access='READ' where role_id=? and access='WRITE'",
                    role);
        if ("OUTSIDE".equals(kind))
            authzJdbc.update(
                    "update asset.equipment set domain_code='OTHER' where id=?", equipment);
        save("{\"version\":0,\"remark\":\"x\"}")
                .andExpect("NO_EDIT".equals(kind) ? status().isForbidden() : status().isNotFound());
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-001 停用旧目录仍可普通文本维护，新型号引用受启用守卫阻止")
    void maintainsTextWithoutReactivatingOldReferences() throws Exception {
        fixture();
        UUID otherModel = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id) values(?,?,?,?)",
                otherModel,
                maker,
                otherModel.toString(),
                leaf);
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", leaf);
        save("{\"version\":0,\"remark\":\"仅维护文字\"}").andExpect(status().isOk());
        save("{\"version\":1,\"modelId\":\"" + otherModel + "\"}").andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select attr_version_id from asset.equipment where id=?",
                                UUID.class,
                                equipment))
                .isEqualTo(oldVersion);
    }

    @Test
    @DisplayName("AC-ASSET-001 新设备REF不借旧字段值，实际范围外404；原同值保留已在换类验证")
    void rejectsNewEquipmentReferenceOutsideReadScope() throws Exception {
        fixture(true);
        UUID target = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'新引用',?,?,'OTHER','RUNNING')",
                target,
                code(),
                leaf,
                specialty);
        save("{\"version\":0,\"attrs\":{\"label\":\"x\",\"linked\":\""
                        + target
                        + "\"},\"attrVersionId\":\""
                        + currentVersion
                        + "\"}")
                .andExpect(status().isNotFound());
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-001 型号范围内出厂编号唯一冲突409而不写历史")
    void duplicateSerialNumberIsConflict() throws Exception {
        fixture();
        authzJdbc.update(
                "insert into asset.equipment(equip_code,name,class_id,specialty_code,domain_code,manufacturer_id,model_id,serial_no,use_status) values(?,'同型号设备',?,?,?,?,?,'DUPLICATE','RUNNING')",
                code(),
                leaf,
                specialty,
                domain,
                maker,
                model);
        save("{\"version\":0,\"serialNo\":\"DUPLICATE\"}").andExpect(status().isConflict());
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-001 元数据字段/种类末级目录经真实配置API保存，不自动登记或重评")
    void savesApprovedMetadataAndCatalogReferences() throws Exception {
        fixture();
        authzJdbc.update(
                "insert into sys.cfg_dict_type(code,name,module_code,hierarchical) values('SE_CATALOG','特种目录夹具','asset',true),('ASSET_CATEGORY','资产分类夹具','asset',false) on conflict(code) do nothing");
        String kind = "K" + UUID.randomUUID().toString().substring(0, 8),
                category = "C" + UUID.randomUUID().toString().substring(0, 8),
                catalog = "P" + UUID.randomUUID().toString().substring(0, 8),
                asset = "A" + UUID.randomUUID().toString().substring(0, 8);
        authzJdbc.update(
                "insert into sys.cfg_dict_item(type_code,code,name,parent_code) values('SE_CATALOG',?,'种类',null),('SE_CATALOG',?,'类别',?),('SE_CATALOG',?,'品种',?),('ASSET_CATEGORY',?,'资产分类',null)",
                kind,
                category,
                kind,
                catalog,
                category,
                asset);
        approvedSave(
                        "{\"version\":0,\"serialNo\":\"SERIAL\",\"manufactureDate\":\"2020-01-02\",\"commissionDate\":\"2021-02-03\",\"specialEquipment\":true,\"seKindCode\":\""
                                + kind
                                + "\",\"seCatalogCode\":\""
                                + catalog
                                + "\",\"assetCategoryCode\":\""
                                + asset
                                + "\",\"finAssetNo\":\"FIN-1\",\"designTagNo\":\"P-1\",\"dynamicSealCount\":5,\"staticSealCount\":8}")
                .andExpect(status().isOk());
        var row =
                authzJdbc.queryForMap(
                        "select serial_no,manufacture_date,commission_date,special_equipment,se_kind_code,se_catalog_code,asset_category_code,fin_asset_no,design_tag_no,dynamic_seal_count,static_seal_count,criticality from asset.equipment where id=?",
                        equipment);
        assertThat(row.get("special_equipment")).isEqualTo(true);
        assertThat(row.get("se_kind_code")).isEqualTo(kind);
        assertThat(row.get("se_catalog_code")).isEqualTo(catalog);
        assertThat(row.get("asset_category_code")).isEqualTo(asset);
        assertThat(row.get("fin_asset_no")).isEqualTo("FIN-1");
        assertThat(row.get("dynamic_seal_count")).isEqualTo(5);
        assertThat(row.get("static_seal_count")).isEqualTo(8);
        assertThat(row.get("criticality")).isEqualTo("A");
    }

    @Test
    @DisplayName("AC-ASSET-001 详情由服务器仅向edit及WRITE返回edit动作，READ不返回")
    void publishesEditActionOnlyWhenWritable() throws Exception {
        fixture(true);
        var first =
                mockMvc.perform(get("/api/v1/asset/equipments/{id}", equipment).session(session))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(
                        json.readTree(first.getResponse().getContentAsString())
                                .path("availableActions")
                                .findValues("code"))
                .extracting(n -> n.asText())
                .containsExactly("edit");
        fixture(true);
        authzJdbc.update(
                "update sys.auth_scope_rule set access='READ' where role_id=? and access='WRITE'",
                role);
        var second =
                mockMvc.perform(get("/api/v1/asset/equipments/{id}", equipment).session(session))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(
                        json.readTree(second.getResponse().getContentAsString())
                                .path("availableActions"))
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"HISTORY", "TEMPLATE", "PARENT"})
    @DisplayName("AC-ASSET-001 真实事务保存返回后篡改旧子表/当前模板/父，提交拒绝并回滚")
    void lateChangesRollBackWholeCommand(String kind) throws Exception {
        fixture();
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        var request = new EquipmentUpdateRequest();
        request.setVersion(json.valueToTree(0));
        request.setAttrs(json.readTree("{\"label\":\"新\",\"linked\":\"" + oldTarget + "\"}"));
        request.setAttrVersionId(currentVersion);
        var snapshot =
                json.createObjectNode()
                        .put("version", 0)
                        .put("attrVersionId", currentVersion.toString());
        snapshot.set("attrs", request.getAttrs());
        confirmReview(submitMaster(session, equipment, snapshot.toString()));
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                tx -> {
                                                    updates.update(equipment, request);
                                                    if ("HISTORY".equals(kind))
                                                        authzJdbc.update(
                                                                "update asset.equipment_sub_row set data='{\"tampered\":true}'::jsonb where equipment_id=?",
                                                                equipment);
                                                    if ("PARENT".equals(kind))
                                                        authzJdbc.update(
                                                                "update asset.equipment set remark='晚变' where id=?",
                                                                equipment);
                                                    if ("TEMPLATE".equals(kind))
                                                        authzJdbc.update(
                                                                "update sys.attr_template_version set definition=jsonb_set(definition,'{fields,0,name}','\"同版本定义晚变\"'::jsonb) where id=?",
                                                                currentVersion);
                                                }))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        unchanged();
        assertThat(
                        authzJdbc.queryForObject(
                                "select data::text from asset.equipment_sub_row where equipment_id=?",
                                String.class,
                                equipment))
                .contains("retained")
                .doesNotContain("tampered");
    }

    @Test
    @DisplayName("AC-ASSET-001 参数FILE本人TEMP实际绑定设备，清空保留历史，其他设备不得复用ACTIVE")
    void bindsEquipmentFileAndRetainsHistoricalOwnership() throws Exception {
        fixture(true);
        var context = (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT");
        UUID actor = ((UserPrincipal) context.getAuthentication().getPrincipal()).userId();
        UUID blob = UUID.randomUUID(), file = UUID.randomUUID();
        String volume = "Q542" + UUID.randomUUID().toString().substring(0, 8);
        authzJdbc.update(
                "insert into sys.file_volume(code,name,root_path,kind) values(?,'元数据夹具','E:/unused-metadata-fixture','LOCAL')",
                volume);
        authzJdbc.update(
                "insert into sys.file_blob(id,sha256,size_bytes,mime_type,volume_code,rel_path) values(?,?,1,'application/pdf',?,'no-bytes-read.pdf')",
                blob,
                (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""),
                volume);
        authzJdbc.update(
                "insert into sys.file_object(id,blob_id,category,original_name,uploader_id,status) values(?,?,'DOCUMENT','元数据.pdf',?,'TEMP')",
                file,
                blob,
                actor);
        approvedSave(
                        "{\"version\":0,\"attrs\":{\"label\":\"文件\",\"files\":[\""
                                + file
                                + "\"]},\"attrVersionId\":\""
                                + currentVersion
                                + "\"}")
                .andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("ACTIVE");
        approvedSave(
                        "{\"version\":1,\"attrs\":{\"label\":\"清空文件\",\"files\":[]},\"attrVersionId\":\""
                                + currentVersion
                                + "\"}")
                .andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and doc_type='EQUIPMENT' and doc_id=? and not removed",
                                Integer.class,
                                file,
                                equipment))
                .isEqualTo(1);
        UUID other = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'其他设备',?,?,?,'RUNNING')",
                other,
                code(),
                leaf,
                specialty,
                domain);
        mockMvc.perform(
                        put("/api/v1/asset/equipments/{id}", other)
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"version\":0,\"attrs\":{\"label\":\"错借文件\",\"files\":[\""
                                                + file
                                                + "\"]},\"attrVersionId\":\""
                                                + currentVersion
                                                + "\"}"))
                .andExpect(status().isNotFound());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                other))
                .isZero();
    }

    void unchanged() {
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_change_log where entity_type='EQUIPMENT' and entity_id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and category='BUSINESS'",
                                Integer.class,
                                equipment))
                .isZero();
    }
}
