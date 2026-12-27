package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.support.EquipmentParameterSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-009 W03 技术档案按原设备和每个引用各自的权限及对象范围读取")
class AC_ASSET_009_EquipmentParameterHttpTest extends EquipmentParameterSupport {

    @Test
    void parentScopeIsNotCombinedAndIsCheckedAgainAfterRevocation() throws Exception {
        pump(UUID.randomUUID(), "EQ0000002", "其他设备", "D-A");
        bind(
                """
                {"fields":[{"code":"a","name":"私有名称","type":"TEXT"}]}""",
                """
                {"a":"私有值"}""");
        parameters()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parameters[0].values[0]").value("私有值"));
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", asset);
        var body =
                parameters()
                        .andExpect(status().isNotFound())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("私有", original.toString());
        authzJdbc.update(
                "update asset.equipment set domain_code='D-A',owner_org_id=? where id=?",
                organizationId(user.approverUserId()),
                asset);
        parameters().andExpect(status().isNotFound());
        authzJdbc.update(
                "update asset.equipment set owner_org_id=? where id=?", user.authorOrgId(), asset);
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:equipment:view'",
                role);
        parameters().andExpect(status().isForbidden());
    }

    @Test
    void requestCannotSupplyVersionValuesOrIdentity() throws Exception {
        bind(
                """
                {"fields":[{"code":"a","name":"原档","type":"TEXT"}]}""",
                """
                {"a":"原值"}""");
        mockMvc.perform(
                        get(URL, asset)
                                .session(session)
                                .param("attrVersionId", UUID.randomUUID().toString())
                                .param("attrs", "{}")
                                .param("actor", user.approverUserId().toString()))
                .andExpect(status().isBadRequest());
        parameters()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parameters[0].values[0]").value("原值"));
    }

    @Test
    void permissionAloneDoesNotRevealOutOfScopeReferences() throws Exception {
        refs(true);
    }

    @Test
    void equipmentReadDoesNotGrantOtherLookups() throws Exception {
        refs(false);
    }

    @Test
    void participantCannotSeePersonHiddenByPersonnelDirectory() throws Exception {
        var outsider = personId(user.approverUserId());
        grantUserPermission(user.authorUserId(), "sys:person:view");
        authzJdbc.update("update sys.org_person set name='范围外人员' where id=?", outsider);
        authzJdbc.update(
                """
                insert into sys.auth_scope_rule(role_id,access,doc_types,org_scope,specialty_scope)
                values(?,'READ',ARRAY['ORG_PERSON']::varchar(40)[],'SELF_ORG','ALL')
                """,
                role);
        authzJdbc.update(
                "insert into sys.auth_doc_participant(doc_type,doc_id,user_id,part_role) values('ORG_PERSON',?,?,'AUTHOR')",
                outsider,
                user.authorUserId());
        session = login(user.authorUsername(), user.authorPassword());
        bind(
                """
            {"fields":[{"code":"contact","name":"联系","type":"REF_PERSON"}]}""",
                """
            {"contact":"%s"}"""
                        .formatted(outsider));
        mockMvc.perform(get("/api/v1/org/persons/{id}", outsider).session(session))
                .andExpect(status().isNotFound());
        var response =
                parameters()
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.parameters[0].values").isEmpty())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8);
        assertThat(response).doesNotContain("范围外人员", outsider.toString());
    }

    private void refs(boolean grant) throws Exception {
        var own = user.authorOrgId();
        var other = organizationId(user.approverUserId());
        var visible = UUID.randomUUID();
        var hidden = UUID.randomUUID();
        pump(visible, "EQ0000002", "获准设备", "D-A");
        pump(hidden, "EQ0000003", "隐藏设备", "D-B");
        var local = location(own, "本地位置");
        var foreign = location(other, "隐藏位置");
        var person = personId(user.authorUserId());
        var outsider = personId(user.approverUserId());
        authzJdbc.update("update sys.org_person set name='本地人员' where id=?", person);
        authzJdbc.update("update sys.org_person set name='隐藏人员' where id=?", outsider);
        authzJdbc.update("update sys.org_unit set name='本地组织' where id=?", own);
        authzJdbc.update("update sys.org_unit set name='隐藏组织' where id=?", other);
        if (grant) {
            for (var p : List.of("asset:location:view", "sys:org:view", "sys:person:view"))
                grantUserPermission(user.authorUserId(), p);
            session = login(user.authorUsername(), user.authorPassword());
        }
        authzJdbc.update(
                """
                insert into sys.auth_scope_rule(role_id,access,doc_types,org_scope,specialty_scope)
                values(?,'READ',ARRAY['ASSET_LOCATION','ORG_UNIT','ORG_PERSON']::varchar(40)[],'SELF_ORG','ALL')
                """,
                role);
        var file = file(asset, "获准资料.pdf");
        var wrong = file(visible, "别处资料.pdf");
        bind(
                """
                {"fields":[{"code":"eq","name":"配套","type":"REF_EQUIPMENT"},
                 {"code":"eq2","name":"配套二","type":"REF_EQUIPMENT"},
                 {"code":"loc","name":"位置","type":"REF_LOCATION"},
                 {"code":"loc2","name":"位置二","type":"REF_LOCATION"},
                 {"code":"org","name":"单位","type":"REF_ORG"},
                 {"code":"org2","name":"单位二","type":"REF_ORG"},
                 {"code":"person","name":"联系","type":"REF_PERSON"},
                 {"code":"person2","name":"联系二","type":"REF_PERSON"},
                 {"code":"files","name":"资料","type":"FILE"},
                 {"code":"wrong","name":"异常","type":"REF_EQUIPMENT"},
                 {"code":"text","name":"读数","type":"TEXT"}]}""",
                """
                {"eq":"%s","eq2":"%s","loc":"%s","loc2":"%s","org":"%s","org2":"%s",
                 "person":"%s","person2":"%s","files":["%s","%s"],"wrong":"无效标识","text":{"key":"嵌套私值"}}"""
                        .formatted(
                                visible, hidden, local, foreign, own, other, person, outsider,
                                wrong, file));
        var body =
                parameters()
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.parameters[0].values[0]").value("获准设备"))
                        .andExpect(jsonPath("$.parameters[8].values.length()").value(1))
                        .andExpect(jsonPath("$.parameters[8].values[0]").value("获准资料.pdf"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("隐藏", "别处资料", "无效标识", "嵌套私值", "thumbnail");
        for (var id :
                List.of(visible, hidden, local, foreign, own, other, person, outsider, file, wrong))
            assertThat(body).doesNotContain(id.toString());
        if (grant) assertThat(body).contains("本地人员", "本地组织", "本地位置");
        else assertThat(body).doesNotContain("本地人员", "本地组织", "本地位置");
    }

    private UUID location(UUID owner, String name) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.location(id,code,name,node_type,path,depth,effective_owner_org_id) values(?,?,?,'SITE',?,1,?)",
                id,
                id.toString().substring(0, 16),
                name,
                "/" + id + "/",
                owner);
        return id;
    }

    private UUID file(UUID parent, String name) {
        UUID id = UUID.randomUUID(), blob = UUID.randomUUID();
        String volume = "Q682" + id.toString().substring(0, 8);
        authzJdbc.update(
                "insert into sys.file_volume(code,name,root_path,kind) values(?,'虚构卷',?,'LOCAL')",
                volume,
                "E:/unused/" + volume);
        authzJdbc.update(
                "insert into sys.file_blob(id,sha256,size_bytes,mime_type,volume_code,rel_path) values(?,?,1,'application/pdf',?,'unused.pdf')",
                blob,
                (id.toString() + blob).replace("-", ""),
                volume);
        authzJdbc.update(
                "insert into sys.file_object(id,blob_id,category,original_name,uploader_id,status) values(?,?,'DOCUMENT',?,?,'ACTIVE')",
                id,
                blob,
                name,
                user.authorUserId());
        authzJdbc.update(
                "insert into sys.file_ref(file_id,doc_type,doc_id,category) values(?,'EQUIPMENT',?,'DOCUMENT')",
                id,
                parent);
        return id;
    }
}
