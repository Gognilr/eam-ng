package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
@DisplayName("AC-ASSET-001 Q-638 重要变更与混改未确认零写入")
class AC_ASSET_001_EquipmentReviewTest extends EquipmentUpdateFixture {
    @Test
    @DisplayName("AC-ASSET-001 另人确认后仅原申请人原快照生效一次")
    void confirmedSnapshot() throws Exception {
        fixture();
        String body = "{\"version\":0,\"name\":\"已核内容\",\"serialNo\":\"B05-test\"}";
        UUID review = submitMaster(session, equipment, body);
        var shown =
                mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .get("/api/v1/asset/equipment-reviews")
                                        .session(reviewerSession))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(shown.getResponse().getContentAsString())
                .contains(review.toString(), "B05-test");
        save(body).andExpect(status().isConflict());
        confirmReview(review);
        save(body.replace("已核内容", "被篡改")).andExpect(status().isConflict());
        save(body).andExpect(status().isOk());
        save(body).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select name from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("已核内容");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_review_line where review_id=? and applied_at is not null",
                                Integer.class,
                                review))
                .isOne();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"serialNo", "finAssetNo"})
    @DisplayName("AC-ASSET-001 Q-635 仅限隔离验证 同一账号混合变更未经确认不应生效")
    void mixedRequiresReview(String key) throws Exception {
        fixture();
        save("{\"version\":0,\"name\":\"普通维护\"}").andExpect(status().isOk());
        String lookup =
                "select jsonb_build_array(name,serial_no,fin_asset_no,version)::text from asset.equipment where id=?";
        String before = authzJdbc.queryForObject(lookup, String.class, equipment);
        assertThat(before).contains("普通维护");
        var result =
                save("{\"version\":1,\"name\":\"混合修改\",\"" + key + "\":\"B05-001\"}").andReturn();
        String after = authzJdbc.queryForObject(lookup, String.class, equipment);
        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        assertThat(after)
                .as("无确认混合修改 " + key + " HTTP " + result.getResponse().getStatus())
                .isEqualTo(before);
    }

    @Test
    @DisplayName("Q-635 无确认时关键分类、制造商、型号和普通备注不得一起生效")
    void classAndModel() throws Exception {
        fixture();
        String content =
                ("{\"version\":0,\"remark\":\"混合送审\",\"classId\":\""
                        + newLeaf
                        + "\",\"manufacturerId\":\""
                        + newMaker
                        + "\",\"modelId\":\""
                        + newModel
                        + "\",\"attrs\":{\"label\":\"新参数\",\"linked\":\""
                        + oldTarget
                        + "\"},\"attrVersionId\":\""
                        + newVersion
                        + "\"}");
        guard("class_maker_model", content);
    }

    @Test
    @DisplayName("Q-635 无确认时监管属性不得直接生效")
    void regulation() throws Exception {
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

        guard(
                "regulation",
                "{\"version\":0,\"specialEquipment\":true,\"seKindCode\":\""
                        + kind
                        + "\",\"seCatalogCode\":\""
                        + catalog
                        + "\"}");
    }

    @Test
    @DisplayName("AC-ASSET-001 已核后版本漂移或确认岗撤权均不能套用")
    void staleApproval() throws Exception {
        fixture();
        var body = "{\"version\":0,\"serialNo\":\"B05-revocation\"}";
        var id = submitMaster(session, equipment, body);
        confirmReview(id);
        authzJdbc.update(
                "delete from sys.auth_role_permission where permission_code='asset:equipment:confirm' and role_id in (select r.role_id from sys.iam_user u join sys.org_person_post p on u.person_id=p.person_id join sys.auth_post_role r on r.post_id=p.post_id where u.id=?)",
                reviewer);
        save(body).andExpect(status().isConflict());
        save("{\"version\":0,\"remark\":\"变化\"}").andExpect(status().isOk());
        save(body).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select serial_no from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isNull();
    }

    @Test
    @DisplayName("AC-ASSET-001 退回只留审批历史，直接调用也不能借用退回结果")
    void rejectedRequest() throws Exception {
        fixture();
        var body = "{\"version\":0,\"serialNo\":\"B05-not-approved\"}";
        var id = submitMaster(session, equipment, body);
        var task = pendingTaskId(reviewer);
        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                                        "/api/v1/approval/tasks/{id}/actions/reject", task)
                                .session(reviewerSession)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsString(
                                                java.util.Map.of(
                                                        "version",
                                                        approvalTaskVersion(task),
                                                        "opinion",
                                                        "需重新核对"))))
                .andExpect(status().is2xxSuccessful());
        assertThat(
                        authzJdbc.queryForObject(
                                "select result from asset.equipment_review where id=?",
                                String.class,
                                id))
                .isEqualTo("REJECTED");
        org.springframework.security.core.context.SecurityContextHolder.setContext(
                (org.springframework.security.core.context.SecurityContext)
                        session.getAttribute("SPRING_SECURITY_CONTEXT"));
        var request = json.readValue(body, com.plant.eam.asset.api.EquipmentUpdateRequest.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> updates.update(equipment, request))
                .isInstanceOf(com.plant.eam.common.api.BizException.class)
                .extracting(e -> ((com.plant.eam.common.api.BizException) e).code())
                .isEqualTo("ASSET-032");
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ORDINARY", "IMPORTANT", "UNKNOWN"})
    @DisplayName("AC-ASSET-001 只放行同模板明确普通参数，未分级不可绕过")
    void parameterPolicy(String level) throws Exception {
        fixture();
        authzJdbc.update(
                "update asset.equipment set attr_version_id=? where id=?",
                currentVersion,
                equipment);
        if (!level.equals("UNKNOWN"))
            authzJdbc.update(
                    "update sys.attr_template_version set definition=jsonb_set(definition,'{fields,0,reviewLevel}',to_jsonb(?::text)) where id=?",
                    level,
                    currentVersion);
        var body =
                json.createObjectNode()
                        .put("version", 0)
                        .put("attrVersionId", currentVersion.toString());
        body.putObject("attrs").put("label", "新值").put("linked", oldTarget.toString());
        save(body.toString()).andExpect(status().is(level.equals("ORDINARY") ? 200 : 409));
        assertThat(
                        authzJdbc.queryForObject(
                                "select attrs->>'label' from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo(level.equals("ORDINARY") ? "新值" : "旧参数");
    }

    void guard(String title, String content) throws Exception {
        String sql =
                "select jsonb_build_array(version,special_equipment,remark,class_id,manufacturer_id,model_id)::text from asset.equipment where id=?";
        var before = authzJdbc.queryForObject(sql, String.class, equipment);
        int code = save(content).andReturn().getResponse().getStatus();
        var after = authzJdbc.queryForObject(sql, String.class, equipment);
        var audits =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_change_log where entity_type='EQUIPMENT' and entity_id=?",
                        Integer.class,
                        equipment);
        System.out.println(
                "R07B05 "
                        + title
                        + " http="
                        + code
                        + " rowChanged="
                        + !before.equals(after)
                        + " auditChanges="
                        + audits);
        assertThat(code).isEqualTo(409);
        assertThat(audits).isZero();
        assertThat(after).as("未经设备组确认不能改主档").isEqualTo(before);
    }
}
