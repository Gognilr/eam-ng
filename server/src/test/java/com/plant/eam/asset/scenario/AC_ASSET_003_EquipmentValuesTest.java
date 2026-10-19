package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.app.EquipmentValuesService;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 Q-517设备当前完整参数/真实目标验证，非保存HTTP验收")
class AC_ASSET_003_EquipmentValuesTest extends AuthzScenarioSupport {
    @Autowired EquipmentValuesService values;
    UUID equipment, target, version, oldVersion, location, person, organization, role, actor;
    static final AtomicInteger sequence = new AtomicInteger(5000000);

    JsonNode input(String field, UUID value) {
        return objectMapper.createObjectNode().put(field, value.toString());
    }

    void fixture() throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        for (String permission :
                List.of(
                        "asset:equipment:edit",
                        "asset:equipment:view",
                        "asset:equipment:record",
                        "asset:location:view",
                        "sys:org:view",
                        "sys:person:view"))
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'WRITE',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'READ',ARRAY['ASSET_LOCATION','ORG_PERSON','ORG_UNIT']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        UUID classification = UUID.randomUUID(), template = UUID.randomUUID();
        equipment = UUID.randomUUID();
        target = UUID.randomUUID();
        version = UUID.randomUUID();
        oldVersion = UUID.randomUUID();
        location = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'参数验证分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        for (UUID id : List.of(equipment, target))
            authzJdbc.update(
                    "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,attrs) values(?,?,'参数验证设备',?,'S-A','D-A','RUNNING','{}'::jsonb)",
                    id,
                    String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                    classification);
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'当前验证模板','EQUIP_CLASS',?,true)",
                template,
                template.toString(),
                classification.toString());
        String fields =
                "[{\"code\":\"equipment\",\"type\":\"REF_EQUIPMENT\"},{\"code\":\"location\",\"type\":\"REF_LOCATION\"},{\"code\":\"organization\",\"type\":\"REF_ORG\"},{\"code\":\"person\",\"type\":\"REF_PERSON\"},{\"code\":\"files\",\"type\":\"FILE\"}]";
        String definition =
                "{\"fields\":"
                        + fields
                        + ",\"subtables\":[{\"code\":\"items\",\"fields\":"
                        + fields
                        + "}],\"recordTypes\":[{\"code\":\"testRecord\",\"fields\":"
                        + fields
                        + "}]}";
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb)),(?,?,2,'PUBLISHED',cast(? as jsonb))",
                oldVersion,
                template,
                definition,
                version,
                template,
                definition);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, template);
        authzJdbc.update(
                "update asset.equipment set attr_version_id=? where id=?", oldVersion, equipment);
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        actor =
                ((UserPrincipal)
                                SecurityContextHolder.getContext()
                                        .getAuthentication()
                                        .getPrincipal())
                        .userId();
        person = personId(actor);
        organization = organizationId(actor);
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,status,effective_owner_org_id) values(?,?,1,'AREA',?,'可见目标位置','ACTIVE',?)",
                location,
                "/" + location + "/",
                "REF" + sequence.incrementAndGet(),
                organization);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-ASSET-003 新设备引用不得选择停用状态")
    void disallowedNewEquipmentReferenceIsRejected() throws Exception {
        fixture();
        authzJdbc.update("update asset.equipment set use_status='IDLE' where id=?", target);
        assertThatThrownBy(() -> values.field(equipment, 0, version, input("equipment", target)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
    }

    @ParameterizedTest
    @ValueSource(strings = {"RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED"})
    void fourAllowedEquipmentStatesUseRealReadScope(String state) throws Exception {
        fixture();
        authzJdbc.update("update asset.equipment set use_status=? where id=?", state, target);
        assertThat(values.field(equipment, 0, version, input("equipment", target)).values())
                .isEqualTo(input("equipment", target));
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", target);
        assertThatThrownBy(() -> values.field(equipment, 0, version, input("equipment", target)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @Test
    void oldTypeAndValueAreRequiredToRetainDisallowedTarget() throws Exception {
        fixture();
        authzJdbc.update("update asset.equipment set use_status='SCRAPPED' where id=?", target);
        authzJdbc.update(
                "update asset.equipment set attrs=cast(? as jsonb) where id=?",
                input("equipment", target).toString(),
                equipment);
        assertThat(values.field(equipment, 0, version, input("equipment", target)).values())
                .isEqualTo(input("equipment", target));
        assertThatThrownBy(
                        () ->
                                values.field(
                                        equipment,
                                        0,
                                        version,
                                        input("equipment", UUID.randomUUID())))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @Test
    void changedOldFieldTypeCannotInventRetention() throws Exception {
        fixture();
        authzJdbc.update("update asset.equipment set use_status='SCRAPPED' where id=?", target);
        authzJdbc.update(
                "update sys.attr_template_version set definition=jsonb_set(definition,'{fields,0,type}','\"TEXT\"'::jsonb) where id=?",
                oldVersion);
        authzJdbc.update(
                "update asset.equipment set attrs=cast(? as jsonb) where id=?",
                input("equipment", target).toString(),
                equipment);
        assertThatThrownBy(() -> values.field(equipment, 0, version, input("equipment", target)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
    }

    @Test
    void realOrganizationPersonAndLocationApisAreUsed() throws Exception {
        fixture();
        var payload =
                objectMapper
                        .createObjectNode()
                        .put("organization", organization.toString())
                        .put("person", person.toString())
                        .put("location", location.toString());
        assertThat(values.field(equipment, 0, version, payload).values()).isEqualTo(payload);
        authzJdbc.update("update asset.location set status='DISABLED' where id=?", location);
        assertThatThrownBy(() -> values.field(equipment, 0, version, payload))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
    }

    @Test
    @DisplayName("AC-ASSET-003 子行不借用根参数旧证明，新RECORD只需record及父WRITE")
    void partitionAndRecordPermissionsRemainIndependent() throws Exception {
        fixture();
        authzJdbc.update("update asset.equipment set use_status='SCRAPPED' where id=?", target);
        authzJdbc.update(
                "update asset.equipment set attrs=cast(? as jsonb) where id=?",
                input("equipment", target).toString(),
                equipment);
        assertThatThrownBy(
                        () ->
                                values.subRow(
                                        equipment,
                                        0,
                                        "items",
                                        null,
                                        version,
                                        input("equipment", target)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        authzJdbc.update("update asset.equipment set use_status='RUNNING' where id=?", target);
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:equipment:edit'",
                role);
        assertThat(
                        values.record(
                                        equipment,
                                        0,
                                        "testRecord",
                                        UUID.randomUUID(),
                                        version,
                                        input("equipment", target))
                                .values())
                .isEqualTo(input("equipment", target));
    }

    @Test
    @DisplayName("AC-ASSET-003 FILE旧值不能绕过实际文件归属，校验阶段不激活")
    void fileValuesAlwaysUseTheActualFileOwner() throws Exception {
        fixture();
        UUID blob = UUID.randomUUID(), file = UUID.randomUUID();
        String volume = "Q533" + UUID.randomUUID().toString().substring(0, 8);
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
        var payload = objectMapper.createObjectNode();
        payload.putArray("files").add(file.toString());
        authzJdbc.update(
                "update asset.equipment set attrs=cast(? as jsonb) where id=?",
                payload.toString(),
                equipment);
        assertThat(values.field(equipment, 0, version, payload).values()).isEqualTo(payload);
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("TEMP");
        authzJdbc.update(
                "update sys.file_object set uploader_id=? where id=?", UUID.randomUUID(), file);
        assertThatThrownBy(() -> values.field(equipment, 0, version, payload))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @Test
    void currentTemplateVersionAndParentPermissionAreRequired() throws Exception {
        fixture();
        assertThatThrownBy(() -> values.field(equipment, 0, oldVersion, input("equipment", target)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:equipment:edit'",
                role);
        assertThatThrownBy(() -> values.field(equipment, 0, version, input("equipment", target)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
    }
}
