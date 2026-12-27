package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.module.SyncOperationHandler;
import com.plant.eam.inspection.app.InspectionAssessmentService;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@TestPropertySource(properties = "eam.security.trusted-proxies=127.0.0.1")
@DisplayName("AC-INSP-007 真实计划原件、岗位、终端、漏检原判及补交")
class AC_INSP_007_FieldUploadTest extends AuthzScenarioSupport {
    @Autowired InspectionAssessmentService assessments;
    @Autowired List<SyncOperationHandler> handlers;
    private final UUID equipment = UUID.randomUUID(), item = UUID.randomUUID();
    private final String uid = UUID.randomUUID().toString().replace("-","").toUpperCase(Locale.ROOT);
    private String fingerprint;
    private String token;
    private long sequence;

    private JsonNode mobile(String path, Object body) throws Exception {
        var request = post("/mapi/v1/" + path).with(r -> {
            r.setRemoteAddr("127.0.0.1");
            return r;
        }).header("X-Client-Cert-Fingerprint",fingerprint).contentType("application/json")
                .content(objectMapper.writeValueAsBytes(body));
        if (token != null) request.header("Authorization","Bearer " + token);
        return objectMapper.readTree(mockMvc.perform(request).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
    }

    private void terminal(DemoUsers users, String kind) throws Exception {
        var device = UUID.randomUUID();
        fingerprint = UUID.randomUUID().toString().replace("-","").repeat(2);
        var now = OffsetDateTime.now(clock);
        authzJdbc.update("""
                insert into sys.iam_device(id,device_no,name,device_kind,mode,owner_user_id,nfc_supported,status)
                values(?,?,'虚构巡检终端',?,'PERSONAL',?,true,'ACTIVE')
                """,device,"T-"+device,kind,users.authorUserId());
        authzJdbc.update("""
                insert into sys.iam_device_cert(device_id,serial_no,fingerprint,subject,not_before,not_after,status)
                values(?,?,?,'CN=fiction',?,?,'VALID')
                """,device,"test-"+device,fingerprint,now.minusDays(1),now.plusDays(1));
        token = null;
        token = mobile("iam/auth/login",Map.of("username",users.authorUsername(),"password",users.authorPassword()))
                .path("accessToken").asString();
        assertThat(token).isNotBlank();
    }

    private Map<String,Object> operation(UUID task, String type, Object data, OffsetDateTime time) {
        return Map.of("opId",UUID.randomUUID(),"seq",++sequence,"opType",type,
                "entityId",task,"payload",data,"fileIds",List.of(),"deviceTime",time.toString());
    }

    private JsonNode push(Map<String,Object> op) throws Exception {
        return mobile("sync/push",Map.of("receiptVersion",3,"ops",List.of(op))).at("/results/0");
    }

    @Test
    @DisplayName("AC-IAM-006 普通手机在真实巡检处理器已注册时仍拒绝，未证明离线不记成功")
    void phoneAndOffline() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(),"inspection:task:execute");
        terminal(users,"PHONE");
        for (var code : List.of("insp.task.start","insp.point.checkin","insp.nfc.abnormal",
                "insp.record.submit","insp.task.complete")) {
            var providers = handlers.stream().filter(h -> code.equals(h.operationCode())).toList();
            assertThat(providers).hasSize(1);
            assertThat(providers.getFirst().allowedDeviceKinds()).containsExactlyInAnyOrder("EX_PHONE","EX_PAD");
            var op = operation(UUID.randomUUID(),code,Map.of("planVersion",0),OffsetDateTime.now(clock));
            var rejected = push(op);
            assertThat(rejected.path("status").asString()).isEqualTo("REJECTED");
            assertThat(rejected.path("code").asString()).isEqualTo("SYNC-003");
            assertThat(authzJdbc.queryForObject("select count(*) from inspection.execution where op_id=?",
                    Integer.class,op.get("opId"))).isZero();
        }
        terminal(users,"EX_PHONE");
        var old = operation(UUID.randomUUID(),"insp.task.start",Map.of("planVersion",0),OffsetDateTime.now(clock).minusDays(1));
        assertThat(push(old).path("code").asString()).isEqualTo("SYNC-001");
    }

    private UUID issue(DemoUsers users) throws Exception {
        var owner = users.authorOrgId();
        UUID cls = UUID.randomUUID(), unit = UUID.randomUUID(), checkpoint = UUID.randomUUID(), group = UUID.randomUUID();
        for (var permission : List.of("inspection:plan:edit","inspection:route:edit","inspection:task:view",
                "inspection:task:execute","inspection:record:view","asset:equipment:view","asset:location:view","sys:org:view"))
            grantUserPermission(users.authorUserId(),permission);
        authzJdbc.update("""
                insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,org_ids,specialty_scope,domain_scope,version)
                values(?,?,'WRITE',array['INSP_PLAN','INSP_TASK','INSP_OBJ_GROUP','INSP_CHECKPOINT',
                    'ASSET_LOCATION','ORG_UNIT','EQUIPMENT']::varchar(40)[],'SPECIFIED',array[?]::uuid[],'ALL','ALL',0)
                """,UUID.randomUUID(),authorRoleId(users),owner);
        var postId = authzJdbc.queryForObject("select post_id from sys.org_person_post where person_id=? and primary_post",
                UUID.class,personId(users.authorUserId()));
        authzJdbc.update("""
                insert into asset.location(id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id,status)
                values(?,?,1,'UNIT',?,'虚构装置',?,?,'ACTIVE')
                """,unit,"/"+unit+"/",unit.toString().substring(0,12),owner,owner);
        authzJdbc.update("""
                insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'虚构类别','MECH')
                """,cls,"/"+cls+"/",cls.toString());
        authzJdbc.update("""
                insert into asset.equipment(id,equip_code,name,class_id,specialty_code,owner_org_id,use_status,unit_id)
                values(?,?,'虚构设备',?,'MECH',?,'RUNNING',?)
                """,equipment,equipment.toString().substring(0,12),cls,owner,unit);
        authzJdbc.update("""
                insert into inspection.equip_check_item(id,equipment_id,customized,layer,code,name,item_type,points,
                  phenomena,applicable_states,photo_rule,sort,enabled)
                values(?,?,true,'SPOT','NOTE','现场备注','TEXT','[]','[]',array['RUNNING'],'NEVER',1,true)
                """,item,equipment);
        authzJdbc.update("""
                insert into inspection.checkpoint(id,code,name,owner_org_id,location_id,enabled,nfc_uid,nfc_bound_at,nfc_bound_by)
                values(?,?,'虚构点位',?,?,true,?,?,?)
                """,checkpoint,checkpoint.toString(),owner,unit,uid,OffsetDateTime.now(clock),users.authorUserId());
        authzJdbc.update("""
                insert into inspection.obj_group(id,code,name,owner_org_id,enabled,layer,checkpoint_id)
                values(?,?,'虚构点检对象',?,true,'SPOT',?)
                """,group,group.toString(),owner,checkpoint);
        authzJdbc.update("insert into inspection.obj_group_equipment values(?,0,?,1)",group,equipment);
        var def = new LinkedHashMap<String,Object>();
        def.put("code",group.toString());
        def.put("name","虚构点检计划");
        def.put("targetKind","OBJ_GROUP");
        def.put("targetId",group);
        def.put("targetVersion",0);
        def.put("layer","SPOT");
        def.put("ownerOrgId",owner);
        def.put("unitId",unit);
        def.put("execPostOrgId",owner);
        def.put("execPostId",postId);
        def.put("nfcRequired",true);
        def.put("enabled",true);
        def.put("validFrom",LocalDate.now(clock).minusDays(1));
        def.put("frequency",Map.of("kind","EVERY_N_HOURS","hours",2,"anchor","00:00"));
        def.put("windowMinutes",30);
        mockMvc.perform(post("/api/v1/inspection/plans").session(login(users.authorUsername(),users.authorPassword()))
                .with(csrf()).contentType("application/json").header("Idempotency-Key",UUID.randomUUID())
                .content(objectMapper.writeValueAsBytes(Map.of("definition",def)))).andExpect(status().isCreated());
        return authzJdbc.queryForObject("""
                select id from inspection.task where obj_group_id=? order by window_start limit 1
                """,UUID.class,group);
    }

    @Test
    @DisplayName("AC-INSP-002、007、008 同号重投、未打卡拒绝、补交保留漏检与漏项，默认不扣分")
    void lateSubmission() throws Exception {
        var users = createDemoUsers();
        var task = issue(users);
        var point = authzJdbc.queryForObject("select id from inspection.task_point where task_id=?",UUID.class,task);
        var now = OffsetDateTime.now(clock);
        authzJdbc.update("update inspection.task set window_start=?,window_end=? where id=?",
                now.minusMinutes(35),now.minusMinutes(5),task);
        assessments.expire(task);
        assessments.expire(task);
        terminal(users,"EX_PHONE");
        var start = operation(task,"insp.task.start",Map.of("planVersion",0),now);
        assertThat(push(start).path("status").asString()).isEqualTo("APPLIED");
        assertThat(push(start).path("status").asString()).isEqualTo("DUPLICATE");
        var reading = Map.of("id",UUID.randomUUID(),"checkItemId",item,"valueText","模拟记录");
        var payload = Map.of("planVersion",0,"seq",1,"taskPointId",point,"machines",List.of(
                Map.of("equipmentId",equipment,"state","RUNNING","readings",List.of(reading))));
        assertThat(push(operation(task,"insp.record.submit",payload,now)).path("code").asString()).isEqualTo("INSP-006");
        var scan = Map.of("planVersion",0,"seq",1,"taskPointId",point,"nfcUid",uid);
        assertThat(push(operation(task,"insp.point.checkin",scan,now)).path("status").asString()).isEqualTo("APPLIED");
        var submit = operation(task,"insp.record.submit",payload,now);
        assertThat(push(submit).path("status").asString()).isEqualTo("APPLIED");
        assertThat(push(submit).path("status").asString()).isEqualTo("DUPLICATE");
        assertThat(push(operation(task,"insp.task.complete",Map.of("planVersion",0),now)).path("status").asString())
                .isEqualTo("APPLIED");
        assertThat(authzJdbc.queryForList("""
                select kind from inspection.assessment where task_id=? order by assessed_at,kind='MISSED' desc
                """,String.class,task)).containsExactly("MISSED","COMPLETED_LATE");
        assertThat(authzJdbc.queryForObject("""
                select jsonb_array_length(missed_items) from inspection.assessment where task_id=? and kind='MISSED'
                """,Integer.class,task)).isOne();
        assertThat(authzJdbc.queryForObject("select count(*) from inspection.record where task_id=?",Integer.class,task)).isOne();
        assertThat(authzJdbc.queryForObject("select count(*) from inspection.penalty where task_id=?",Integer.class,task)).isZero();
        var session = login(users.authorUsername(),users.authorPassword());
        var response = mockMvc.perform(get("/api/v1/inspection/tasks/{id}/execution",task).session(session))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(objectMapper.readTree(response.getContentAsByteArray()).path("assessments").size()).isEqualTo(2);
        assertThat(response.getContentAsString()).doesNotContain(uid);
    }
}
