package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.app.EquipmentChangeApprovalListener;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
@DisplayName("AC-ASSET-007 Q583审批回调必须绑定真实当前实例")
class AC_ASSET_007_EquipmentChangeCallbackTest extends AuthzScenarioSupport {
    @Autowired EquipmentChangeApprovalListener listener;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

    UUID pending() {
        var users = createDemoUsers();
        UUID classification = UUID.randomUUID(),
                equipment = UUID.randomUUID(),
                id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'回调分类','S-A','D-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,owner_org_id) values(?,?,'回调设备',?,'S-A','D-A','STANDBY',?)",
                equipment,
                "EQ" + UUID.randomUUID().toString().substring(0, 7),
                classification,
                users.authorOrgId());
        authzJdbc.update(
                """
            insert into asset.equipment_change(id,doc_no,status,change_type,equipment_id,equipment_code,equipment_name,
                owner_org_id,specialty_code,domain_code,reason,applicant_id,applicant_name,applicant_org_id)
            values(?,?,'PENDING_APPROVAL','SEAL',?,'EQ0000001','回调原设备',?,'S-A','D-A','原原因',?,'原申请人',?)
            """,
                id,
                UUID.randomUUID().toString(),
                equipment,
                users.authorOrgId(),
                users.authorUserId(),
                users.authorOrgId());
        return id;
    }

    void rejectsUnrelated(String gate) {
        UUID id = pending();
        EquipmentChangeApprovalListener target =
                org.springframework.test.util.AopTestUtils.getUltimateTargetObject(listener);
        new org.springframework.transaction.support.TransactionTemplate(transactions)
                .executeWithoutResult(
                        tx ->
                                target.onApprovalCompleted(
                                        new ApprovalCompleted(
                                                UUID.randomUUID(),
                                                "EQUIP_CHANGE",
                                                id,
                                                gate,
                                                ApprovalResult.APPROVED,
                                                "伪造完成")));
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from asset.equipment_change where id=?",
                                String.class,
                                id))
                .isEqualTo("PENDING_APPROVAL");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.lc_state_log where doc_type='EQUIP_CHANGE' and doc_id=?",
                                Long.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?", Long.class, id))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-007 错误闸门不能推进审批中的申请")
    void rejectsWrongGate() {
        rejectsUnrelated("OTHER_GATE");
    }

    @Test
    @DisplayName("AC-ASSET-007 无实际绑定及真实完成证明的实例不能推进申请")
    void rejectsUnprovenInstance() {
        rejectsUnrelated("APPROVAL");
    }
}
