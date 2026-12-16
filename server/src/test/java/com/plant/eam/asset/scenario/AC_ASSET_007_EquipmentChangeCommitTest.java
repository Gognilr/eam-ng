package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.api.EquipmentChangeActionRequest;
import com.plant.eam.asset.app.EquipmentChangeApplyService;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@DisplayName("AC-ASSET-007 独立复核：提交时身份与完整申请冻结，模块表边界")
class AC_ASSET_007_EquipmentChangeCommitTest extends AuthzScenarioSupport {
    @Autowired EquipmentChangeApplyService changes;
    @Autowired PlatformTransactionManager transactions;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-ASSET-007 申请服务不得跨模块直接读取人员表")
    void noOrganizationTableAccess() throws Exception {
        assertThat(
                        Files.readString(
                                Path.of(
                                        "src/main/java/com/plant/eam/asset/app/EquipmentChangeApplyService.java")))
                .doesNotContain("sys.org_person");
    }

    @Test
    @DisplayName("AC-ASSET-007 执行返回后身份丢失，提交拒绝并回滚状态、时间、履历及审计")
    void rejectsIdentityLossBeforeCommit() {
        exercise(true);
    }

    @Test
    @DisplayName("AC-ASSET-007 执行返回后同事务篡改申请，提交拒绝并完整回滚")
    void rejectsChangedReceiptBeforeCommit() {
        exercise(false);
    }

    private void exercise(boolean loseIdentity) {
        var users = createDemoUsers();
        UUID role = authorRoleId(users);
        for (String permission : List.of("asset:change:view", "asset:change:execute"))
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        authzJdbc.update(
                "insert into"
                        + " sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version)"
                        + " values(?,?,'WRITE',ARRAY['EQUIP_CHANGE','EQUIPMENT']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        UUID classification = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code)"
                        + " values(?,?,1,?,'提交复核分类','S-A','D-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        UUID equipment =
                authzJdbc.queryForObject(
                        "insert into"
                                + " asset.equipment(equip_code,name,class_id,specialty_code,domain_code,use_status,owner_org_id)"
                                + " values(?,'提交复核设备',?,'S-A','D-A','STANDBY',?) returning id",
                        UUID.class,
                        "EQ" + UUID.randomUUID().toString().replace("-", "").substring(0, 7),
                        classification,
                        users.authorOrgId());
        UUID id =
                authzJdbc.queryForObject(
                        "insert into"
                                + " asset.equipment_change(doc_no,status,change_type,equipment_id,equipment_code,equipment_name,owner_org_id,specialty_code,domain_code,reason,status_before,applicant_id,applicant_name,applicant_org_id)"
                                + " values(?,'APPROVED','SEAL',?,'EQ0000001','原设备',?,'S-A','D-A','原原因','STANDBY',?,'原申请人',?)"
                                + " returning id",
                        UUID.class,
                        UUID.randomUUID().toString(),
                        equipment,
                        users.authorOrgId(),
                        users.authorUserId(),
                        users.authorOrgId());
        var principal =
                new UserPrincipal(
                        users.authorUserId(),
                        personId(users.authorUserId()),
                        users.authorOrgId(),
                        users.authorUsername(),
                        false,
                        List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                principal, null, principal.getAuthorities()));
        var request = new EquipmentChangeActionRequest();
        request.setVersion(objectMapper.readTree("0"));
        request.setExecutedAt(OffsetDateTime.parse("2026-10-20T10:30:00+09:00"));
        var returned = new java.util.concurrent.atomic.AtomicBoolean();
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                tx -> {
                                                    var result = changes.execute(id, request);
                                                    assertThat(result.status()).isEqualTo("DONE");
                                                    returned.set(true);
                                                    if (loseIdentity)
                                                        SecurityContextHolder.clearContext();
                                                    else
                                                        authzJdbc.update(
                                                                "update asset.equipment_change set"
                                                                        + " reason='晚变' where id=?",
                                                                id);
                                                }))
                .isInstanceOf(BizException.class);
        assertThat(returned).isTrue();
        assertThat(
                        authzJdbc.queryForMap(
                                "select status,version,reason from asset.equipment_change where"
                                        + " id=?",
                                id))
                .containsEntry("status", "APPROVED")
                .containsEntry("version", 0)
                .containsEntry("reason", "原原因");
        assertThat(
                        authzJdbc.queryForObject(
                                "select executed_at from asset.equipment_change where id=?",
                                OffsetDateTime.class,
                                id))
                .isNull();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.lc_state_log where"
                                        + " doc_type='EQUIP_CHANGE' and doc_id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and"
                                        + " action='asset.change.execute'",
                                Integer.class,
                                id))
                .isZero();
    }
}
