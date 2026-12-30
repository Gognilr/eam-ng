package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.module.SyncOperationHandler;
import com.plant.eam.inspection.app.InspectionAssessmentService;
import com.plant.eam.maint.api.WorkOrderApi;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@TestPropertySource(properties = "eam.security.trusted-proxies=127.0.0.1")
@DisplayName("AC-INSP-007 真实计划原件、岗位、终端、漏检原判及补交")
class AC_INSP_007_FieldUploadTest extends AuthzScenarioSupport {
    @Autowired InspectionAssessmentService assessments;
    @Autowired List<SyncOperationHandler> handlers;
    private final UUID equipment = UUID.randomUUID(), item = UUID.randomUUID();
    private final String uid =
            UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT);
    private String fingerprint;
    private String token;
    private long sequence;

    @MockitoSpyBean WorkOrderApi workOrders;
    @Autowired TransactionTemplate transactions;

    // B03、B04。先查同事务尚未承接的原件，再由真实工单服务接续；提交后另查最终状态。
    private AtomicReference<UUID> observeIntake(boolean urgent) {
        var pending = new AtomicReference<UUID>();
        transactions.executeWithoutResult(
                status ->
                        org.mockito.Mockito.doAnswer(
                                        call -> {
                                            WorkOrderApi.Request request = call.getArgument(0);
                                            var anomaly = request.anomalyId();
                                            if (urgent) {
                                                var id =
                                                        authzJdbc.queryForObject(
                                                                """
                    select id from inspection.anomaly where equipment_id=? and dual_branch and status='PENDING'
                    and occurrence_count=1 and source='URGENT_BUTTON'
                    """,
                                                                UUID.class,
                                                                equipment);
                                                assertThat(
                                                                authzJdbc.queryForList(
                                                                        """
                    select target_type from inspection.anomaly_branch where anomaly_id=?
                    and target_id is null and stage='PENDING_CONNECTION'
                    """,
                                                                        String.class,
                                                                        id))
                                                        .containsExactlyInAnyOrder("WO", "HAZARD");
                                                assertThat(id).isEqualTo(anomaly);
                                            } else {
                                                assertThat(
                                                                authzJdbc.queryForObject(
                                                                        """
                    select count(*) from inspection.anomaly_branch where anomaly_id=? and request='DRAFT'
                    and target_id is null and stage='PENDING_CONNECTION'
                    """,
                                                                        Integer.class,
                                                                        anomaly))
                                                        .isOne();
                                            }
                                            assertThat(pending.compareAndSet(null, anomaly))
                                                    .isTrue();
                                            return call.callRealMethod();
                                        })
                                .when(workOrders)
                                .createDraftFromSource(org.mockito.Mockito.any()));
        return pending;
    }

    private void configureAnomalies(DemoUsers users) throws Exception {
        for (String p :
                List.of(
                        "inspection:anomaly:view",
                        "inspection:anomaly:handle",
                        "inspection:anomaly:report")) grantUserPermission(users.authorUserId(), p);
        authzJdbc.update(
                """
                insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,org_ids,specialty_scope,domain_scope,version)
                values(?,?,'WRITE',array['INSP_ANOMALY']::varchar(40)[],'SPECIFIED',array[?]::uuid[],'ALL','ALL',0)
                """,
                UUID.randomUUID(),
                authorRoleId(users),
                users.authorOrgId());
        var loader = getClass().getClassLoader();
        try (var in = loader.getResourceAsStream("db/seed/default/config/number-rules.json")) {
            for (var rule : objectMapper.readTree(in))
                if (Set.of("INSP_ANOMALY", "HAZARD").contains(rule.path("code").asString()))
                    authzJdbc.update(
                            """
                        insert into sys.cfg_number_rule(id,created_at,updated_at,version,code,name,segments,enabled)
                        values(?,?,?,0,?,?,?::jsonb,true) on conflict(code) do nothing
                        """,
                            UUID.randomUUID(),
                            OffsetDateTime.now(clock),
                            OffsetDateTime.now(clock),
                            rule.path("code").asString(),
                            rule.path("name").asString(),
                            rule.at("/content/segments").toString());
        }
        try (var in = loader.getResourceAsStream("db/seed/default/rule/INSP_ANOMALY_POLICY.json")) {
            var policy = objectMapper.readTree(in).at("/0/content");
            UUID set = UUID.randomUUID(), v = UUID.randomUUID();
            var at = OffsetDateTime.now(clock).minusDays(1);
            if (authzJdbc.update(
                            """
                    insert into sys.rule_set(id,created_at,updated_at,version,type_code,name)
                    values(?,?,?,0,'INSP_ANOMALY_POLICY','虚构异常策略') on conflict do nothing
                    """,
                            set,
                            at,
                            at)
                    == 0) return;
            authzJdbc.update(
                    """
                    insert into sys.rule_set_version(id,created_at,updated_at,version,rule_set_id,version_no,
                      status,hit_policy,effective_from,published_at,change_note)
                    values(?,?,?,0,?,1,'PUBLISHED','FIRST',?,?,'虚构策略')
                    """,
                    v,
                    at,
                    at,
                    set,
                    at,
                    at);
            for (var row : policy.path("rows"))
                authzJdbc.update(
                        """
                        insert into sys.rule_row(id,created_at,updated_at,version,version_id,seq,name,condition,outputs,enabled)
                        values(?,?,?,0,?,?,?,?::jsonb,?::jsonb,true)
                        """,
                        UUID.randomUUID(),
                        at,
                        at,
                        v,
                        row.path("seq").asInt(),
                        row.path("name").asString(),
                        row.path("condition").toString(),
                        row.path("outputs").toString());
            authzJdbc.update("update sys.rule_set set current_version_id=? where id=?", v, set);
        }
    }

    @Nested
    @DisplayName("AC-INSP-004 原任务同点发现合并，草稿只留一份待接事实")
    class AC_INSP_004_OriginTest {
        @Test
        void mergeAndReplay() throws Exception {
            var users = createDemoUsers();
            configureAnomalies(users);
            var pending = observeIntake(false);
            var first = issue(users, true);
            terminal(users, "EX_PHONE");
            var tasks =
                    authzJdbc.queryForList(
                            """
                    select id from inspection.task where plan_id=(select plan_id from inspection.task where id=?)
                    order by window_start limit 2
                    """,
                            UUID.class,
                            first);
            assertThat(tasks).hasSize(2);
            int reading = 0;
            for (var task : tasks) {
                var now = OffsetDateTime.now(clock);
                authzJdbc.update(
                        """
                        update inspection.task set window_start=?,window_end=?,
                            snapshot=jsonb_set(snapshot,'{checks,0,items,0,item,countLevel}','"ALARM"')
                        where id=?
                        """,
                        now.minusMinutes(++reading),
                        now.plusMinutes(26),
                        task);
                var point =
                        row(pull(Map.of()).get("insp.route"), task)
                                .at("/fields/stops/0/taskPointId")
                                .asString();
                assertThat(
                                push(operation(
                                                task,
                                                "insp.task.start",
                                                Map.of("planVersion", 0),
                                                now))
                                        .path("status")
                                        .asString())
                        .isEqualTo("APPLIED");
                assertThat(
                                push(operation(
                                                task,
                                                "insp.point.checkin",
                                                Map.of(
                                                        "planVersion",
                                                        0,
                                                        "seq",
                                                        1,
                                                        "taskPointId",
                                                        point,
                                                        "nfcUid",
                                                        uid),
                                                now))
                                        .path("status")
                                        .asString())
                        .isEqualTo("APPLIED");
                var value =
                        Map.of(
                                "id",
                                UUID.randomUUID(),
                                "checkItemId",
                                item,
                                "pointCode",
                                "A",
                                "valueInt",
                                reading);
                var op =
                        operation(
                                task,
                                "insp.record.submit",
                                Map.of(
                                        "planVersion",
                                        0,
                                        "seq",
                                        1,
                                        "taskPointId",
                                        point,
                                        "machines",
                                        List.of(
                                                Map.of(
                                                        "equipmentId",
                                                        equipment,
                                                        "state",
                                                        "RUNNING",
                                                        "readings",
                                                        List.of(value)))),
                                now);
                assertThat(push(op).path("status").asString()).isEqualTo("APPLIED");
                assertThat(push(op).path("status").asString()).isEqualTo("DUPLICATE");
            }
            var anomaly =
                    authzJdbc.queryForObject(
                            """
                    select id from inspection.anomaly where equipment_id=? and point_code='A' and occurrence_count=2
                    and level='ALARM' and handle_deadline is not null and status='PENDING'
                    """,
                            UUID.class,
                            equipment);
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from inspection.anomaly_occurrence where anomaly_id=?",
                                    Integer.class,
                                    anomaly))
                    .isEqualTo(2);
            assertThat(pending.get()).isEqualTo(anomaly);
            assertThat(
                            authzJdbc.queryForObject(
                                    """
                    select count(*) from inspection.anomaly_branch where anomaly_id=? and request='DRAFT'
                    and target_id is null and stage='SOURCE_DRAFT' and draft_id is not null and active
                    """,
                                    Integer.class,
                                    anomaly))
                    .isOne();
            var window =
                    mobile(
                            "sync/pull",
                            Map.of(
                                    "appVersion",
                                    "1.0.0",
                                    "datasets",
                                    List.of("insp.anomaly-open")));
            assertThat(window.at("/datasets/0/rows").toString())
                    .contains(anomaly.toString())
                    .doesNotContain(uid);
            var now = OffsetDateTime.now(clock);
            var observe =
                    operation(
                            anomaly,
                            "insp.anomaly.handle",
                            Map.of(
                                    "action",
                                    "observe",
                                    "version",
                                    1,
                                    "observeUntil",
                                    now.plusHours(2).toString(),
                                    "comment",
                                    "虚构观察"),
                            now);
            assertThat(push(observe).path("status").asString()).isEqualTo("APPLIED");
            assertThat(push(observe).path("status").asString()).isEqualTo("DUPLICATE");
            var stale =
                    operation(
                            anomaly,
                            "insp.anomaly.handle",
                            Map.of("action", "recheck-ok", "version", 1),
                            now);
            assertThat(push(stale).path("status").asString()).isEqualTo("REJECTED");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select status from inspection.anomaly where id=?",
                                    String.class,
                                    anomaly))
                    .isEqualTo("OBSERVING");
            var ok =
                    operation(
                            anomaly,
                            "insp.anomaly.handle",
                            Map.of("action", "recheck-ok", "version", 2),
                            now);
            assertThat(push(ok).path("status").asString()).isEqualTo("APPLIED");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select status from inspection.anomaly where id=?",
                                    String.class,
                                    anomaly))
                    .isEqualTo("CLOSED");
            assertThat(
                            authzJdbc.queryForList(
                                    """
                    select action from inspection.anomaly_action where anomaly_id=? order by version
                    """,
                                    String.class,
                                    anomaly))
                    .containsExactly("RAISED", "FOUND", "observe", "recheck-ok");
            assertThat(
                            authzJdbc.queryForObject(
                                    """
                    select count(*) from inspection.anomaly_branch where anomaly_id=? and active
                    """,
                                    Integer.class,
                                    anomaly))
                    .isZero();
        }
    }

    @Nested
    @DisplayName("AC-INSP-006 紧急来源无打卡可报，未接入的双支不能记成功")
    class AC_INSP_006_UrgentTest {
        @Test
        void withoutCheckin() throws Exception {
            var users = createDemoUsers();
            configureAnomalies(users);
            var pending = observeIntake(true);
            issue(users);
            var session = login(users.authorUsername(), users.authorPassword());
            var blob = UUID.randomUUID();
            var file = UUID.randomUUID();
            String volume = "F" + file.toString().substring(0, 8);
            authzJdbc.update(
                    "insert into sys.file_volume(code,name,root_path,kind) values(?,'虚构卷','E:/unused-photo','LOCAL')",
                    volume);
            authzJdbc.update(
                    """
                    insert into sys.file_blob(id,sha256,size_bytes,mime_type,volume_code,rel_path)
                    values(?,?,1,'image/png',?,'unused.png')
                    """,
                    blob,
                    (file.toString() + blob).replace("-", ""),
                    volume);
            authzJdbc.update(
                    """
                    insert into sys.file_object(id,blob_id,category,original_name,uploader_id,status)
                    values(?,?,'PHOTO','虚构照片.png',?,'TEMP')
                    """,
                    file,
                    blob,
                    users.authorUserId());
            var key = UUID.randomUUID();
            var payload =
                    Map.of(
                            "equipmentId",
                            equipment,
                            "level",
                            "URGENT",
                            "description",
                            "虚构现场紧急上报",
                            "photos",
                            List.of(Map.of("fileId", file)));
            for (int n = 0; n < 2; n++)
                mockMvc.perform(
                                post("/api/v1/inspection/anomalies")
                                        .session(session)
                                        .with(csrf())
                                        .header("Idempotency-Key", key)
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsBytes(payload)))
                        .andExpect(result -> assertThat(result.getResolvedException()).isNull())
                        .andExpect(status().isCreated());
            var id = pending.get();
            assertThat(id).isNotNull();
            assertThat(
                            authzJdbc.queryForObject(
                                    """
                select count(*) from inspection.anomaly where id=? and equipment_id=? and dual_branch
                  and status='HANDLING' and occurrence_count=1 and source='URGENT_BUTTON'
                """,
                                    Integer.class,
                                    id,
                                    equipment))
                    .isOne();
            assertThat(
                            authzJdbc.queryForList(
                                    """
                select target_type from inspection.anomaly_branch where anomaly_id=? and active
                 and ((target_type='WO' and target_id is null and stage='SOURCE_DRAFT' and draft_id is not null)
                      or (target_type='HAZARD' and target_id is not null and hazard_version=0))
                """,
                                    String.class,
                                    id))
                    .containsExactlyInAnyOrder("WO", "HAZARD");
            for (int version : List.of(0, 1)) {
                mockMvc.perform(
                                post("/api/v1/inspection/anomalies/{id}/actions/onsite-fixed", id)
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsBytes(
                                                        Map.of(
                                                                "version", version, "comment",
                                                                "不应绕过双支", "photos", List.of()))))
                        .andExpect(status().isConflict());
            }
        }
    }

    private JsonNode mobile(String path, Object body) throws Exception {
        var request =
                post("/mapi/v1/" + path)
                        .with(
                                r -> {
                                    r.setRemoteAddr("127.0.0.1");
                                    return r;
                                })
                        .header("X-Client-Cert-Fingerprint", fingerprint)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsBytes(body));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return objectMapper.readTree(
                mockMvc.perform(request)
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray());
    }

    private void terminal(DemoUsers users, String kind) throws Exception {
        var device = UUID.randomUUID();
        fingerprint = UUID.randomUUID().toString().replace("-", "").repeat(2);
        var now = OffsetDateTime.now(clock);
        authzJdbc.update(
                """
                insert into sys.iam_device(id,device_no,name,device_kind,mode,owner_user_id,nfc_supported,status)
                values(?,?,'虚构巡检终端',?,'PERSONAL',?,true,'ACTIVE')
                """,
                device,
                "T-" + device,
                kind,
                users.authorUserId());
        authzJdbc.update(
                """
                insert into sys.iam_device_cert(device_id,serial_no,fingerprint,subject,not_before,not_after,status)
                values(?,?,?,'CN=fiction',?,?,'VALID')
                """,
                device,
                "test-" + device,
                fingerprint,
                now.minusDays(1),
                now.plusDays(1));
        token = null;
        token =
                mobile(
                                "iam/auth/login",
                                Map.of(
                                        "username",
                                        users.authorUsername(),
                                        "password",
                                        users.authorPassword()))
                        .path("accessToken")
                        .asString();
        assertThat(token).isNotBlank();
    }

    private Map<String, Object> operation(
            UUID task, String type, Object data, OffsetDateTime time) {
        return Map.of(
                "opId",
                UUID.randomUUID(),
                "seq",
                ++sequence,
                "opType",
                type,
                "entityId",
                task,
                "payload",
                data,
                "fileIds",
                List.of(),
                "deviceTime",
                time.toString());
    }

    private JsonNode push(Map<String, Object> op) throws Exception {
        return mobile("sync/push", Map.of("receiptVersion", 3, "ops", List.of(op)))
                .at("/results/0");
    }

    @Test
    @DisplayName("AC-IAM-006 普通手机在真实巡检处理器已注册时仍拒绝，未证明离线不记成功")
    void phoneAndOffline() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "inspection:task:execute");
        terminal(users, "PHONE");
        var defaults = mobile("sync/pull", Map.of("appVersion", "1.0.0"));
        for (var page : defaults.path("datasets"))
            assertThat(page.path("code").asString()).doesNotStartWith("insp.");
        var unavailable =
                post("/mapi/v1/sync/pull")
                        .with(
                                r -> {
                                    r.setRemoteAddr("127.0.0.1");
                                    return r;
                                })
                        .header("X-Client-Cert-Fingerprint", fingerprint)
                        .header("Authorization", "Bearer " + token)
                        .contentType("application/json")
                        .content(
                                objectMapper.writeValueAsBytes(
                                        Map.of("appVersion", "1.0.0", "datasets", WINDOWS)));
        var refused =
                mockMvc.perform(unavailable)
                        .andExpect(status().isServiceUnavailable())
                        .andReturn()
                        .getResponse();
        assertThat(objectMapper.readTree(refused.getContentAsByteArray()).path("code").asString())
                .isEqualTo("SYNC-002");
        for (var code :
                List.of(
                        "insp.task.start",
                        "insp.point.checkin",
                        "insp.nfc.abnormal",
                        "insp.record.submit",
                        "insp.task.complete",
                        "insp.anomaly.report",
                        "insp.anomaly.urgent",
                        "insp.anomaly.handle")) {
            var providers = handlers.stream().filter(h -> code.equals(h.operationCode())).toList();
            assertThat(providers).hasSize(1);
            assertThat(providers.getFirst().allowedDeviceKinds())
                    .containsExactlyInAnyOrder("EX_PHONE", "EX_PAD");
            var op =
                    operation(
                            UUID.randomUUID(),
                            code,
                            Map.of("planVersion", 0),
                            OffsetDateTime.now(clock));
            var rejected = push(op);
            assertThat(rejected.path("status").asString()).isEqualTo("REJECTED");
            assertThat(rejected.path("code").asString()).isEqualTo("SYNC-003");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from inspection.execution where op_id=?",
                                    Integer.class,
                                    op.get("opId")))
                    .isZero();
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from inspection.anomaly_action where op_id=?",
                                    Integer.class,
                                    op.get("opId")))
                    .isZero();
        }
        terminal(users, "EX_PHONE");
        var old =
                operation(
                        UUID.randomUUID(),
                        "insp.task.start",
                        Map.of("planVersion", 0),
                        OffsetDateTime.now(clock).minusDays(1));
        assertThat(push(old).path("code").asString()).isEqualTo("SYNC-001");
    }

    private UUID issue(DemoUsers users) throws Exception {
        return issue(users, false);
    }

    private UUID issue(DemoUsers users, boolean counting) throws Exception {
        return issue(users, counting, false);
    }

    private UUID issue(DemoUsers users, boolean counting, boolean byTeam) throws Exception {
        var owner = users.authorOrgId();
        UUID cls = UUID.randomUUID(),
                unit = UUID.randomUUID(),
                checkpoint = UUID.randomUUID(),
                group = UUID.randomUUID();
        for (var permission :
                List.of(
                        "inspection:plan:edit",
                        "inspection:route:edit",
                        "inspection:task:view",
                        "inspection:task:execute",
                        "inspection:record:view",
                        "asset:equipment:view",
                        "asset:location:view",
                        "sys:org:view")) grantUserPermission(users.authorUserId(), permission);
        authzJdbc.update(
                """
                insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,org_ids,specialty_scope,domain_scope,version)
                values(?,?,'WRITE',array['INSP_PLAN','INSP_TASK','INSP_OBJ_GROUP','INSP_CHECKPOINT',
                    'ASSET_LOCATION','ORG_UNIT','EQUIPMENT']::varchar(40)[],'SPECIFIED',array[?]::uuid[],'ALL','ALL',0)
                """,
                UUID.randomUUID(),
                authorRoleId(users),
                owner);
        var postId =
                authzJdbc.queryForObject(
                        "select post_id from sys.org_person_post where person_id=? and primary_post",
                        UUID.class,
                        personId(users.authorUserId()));
        authzJdbc.update(
                """
                insert into asset.location(id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id,status)
                values(?,?,1,'UNIT',?,'虚构装置',?,?,'ACTIVE')
                """,
                unit,
                "/" + unit + "/",
                unit.toString().substring(0, 12),
                owner,
                owner);
        authzJdbc.update(
                """
                insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'虚构类别','MECH')
                """,
                cls,
                "/" + cls + "/",
                cls.toString());
        authzJdbc.update(
                """
                insert into asset.equipment(id,equip_code,name,class_id,specialty_code,owner_org_id,use_status,unit_id)
                values(?,?,'虚构设备',?,'MECH',?,'RUNNING',?)
                """,
                equipment,
                equipment.toString().substring(0, 12),
                cls,
                owner,
                unit);
        authzJdbc.update(
                """
                insert into inspection.equip_check_item(id,equipment_id,customized,layer,code,name,item_type,points,
                  phenomena,applicable_states,photo_rule,sort,enabled)
                values(?,?,true,'SPOT','NOTE','现场备注','TEXT','[]','[]',array['RUNNING'],'NEVER',1,true)
                """,
                item,
                equipment);
        if (counting) {
            authzJdbc.update(
                    """
                    update inspection.equip_check_item set item_type='COUNT',count_level='WARN',
                        points='[{"code":"A","name":"虚构测点"}]' where id=?
                    """,
                    item);
        }
        authzJdbc.update(
                """
                insert into inspection.checkpoint(id,code,name,owner_org_id,location_id,enabled,nfc_uid,nfc_bound_at,nfc_bound_by)
                values(?,?,'虚构点位',?,?,true,?,?,?)
                """,
                checkpoint,
                checkpoint.toString(),
                owner,
                unit,
                uid,
                OffsetDateTime.now(clock),
                users.authorUserId());
        authzJdbc.update(
                """
                insert into inspection.obj_group(id,code,name,owner_org_id,enabled,layer,checkpoint_id)
                values(?,?,'虚构点检对象',?,true,'SPOT',?)
                """,
                group,
                group.toString(),
                owner,
                checkpoint);
        authzJdbc.update(
                "insert into inspection.obj_group_equipment values(?,0,?,1)", group, equipment);
        var def = new LinkedHashMap<String, Object>();
        def.put("code", group.toString());
        def.put("name", "虚构点检计划");
        def.put("targetKind", "OBJ_GROUP");
        def.put("targetId", group);
        def.put("targetVersion", 0);
        def.put("layer", "SPOT");
        def.put("ownerOrgId", owner);
        def.put("unitId", unit);
        if (byTeam) {
            def.put("execOrgId", owner);
        } else {
            def.put("execPostOrgId", owner);
            def.put("execPostId", postId);
        }
        def.put("nfcRequired", true);
        def.put("enabled", true);
        def.put("validFrom", LocalDate.now(clock).minusDays(1));
        def.put("frequency", Map.of("kind", "EVERY_N_HOURS", "hours", 2, "anchor", "00:00"));
        def.put("windowMinutes", 30);
        mockMvc.perform(
                        post("/api/v1/inspection/plans")
                                .session(login(users.authorUsername(), users.authorPassword()))
                                .with(csrf())
                                .contentType("application/json")
                                .header("Idempotency-Key", UUID.randomUUID())
                                .content(objectMapper.writeValueAsBytes(Map.of("definition", def))))
                .andExpect(status().isCreated());
        return authzJdbc.queryForObject(
                """
                select id from inspection.task where obj_group_id=? order by window_start limit 1
                """,
                UUID.class,
                group);
    }

    private static final Set<String> WINDOWS =
            Set.of("insp.task", "insp.route", "insp.equip-item", "insp.last-value");

    private Map<String, JsonNode> pull(Map<String, ?> held) throws Exception {
        var result =
                mobile(
                        "sync/pull",
                        Map.of("appVersion", "1.0.0", "datasets", WINDOWS, "windowed", held));
        var pages = new HashMap<String, JsonNode>();
        for (var page : result.path("datasets")) {
            assertThat(page.hasNonNull("cursor")).isFalse();
            assertThat(pages.put(page.path("code").asString(), page)).isNull();
        }
        assertThat(pages.keySet()).isEqualTo(WINDOWS);
        return pages;
    }

    private static JsonNode row(JsonNode page, UUID id) {
        for (var row : page.path("rows"))
            if (id.toString().equals(row.path("id").asString())) return row;
        throw new AssertionError("窗口未返回预期任务");
    }

    private static Map<String, Object> held(Map<String, JsonNode> pages) {
        var versions = new HashMap<String, Object>();
        pages.forEach(
                (code, page) -> {
                    var local = new ArrayList<Object>();
                    for (var row : page.path("rows"))
                        local.add(
                                Map.of(
                                        "id",
                                        row.path("id").asString(),
                                        "version",
                                        row.path("version").asLong()));
                    versions.put(code, local);
                });
        return versions;
    }

    @Nested
    @DisplayName("AC-SYNC-002 计划改派重排后原班组撤回全部任务和点位")
    class AC_SYNC_002_InspectionWithdrawalTest {
        @Test
        void reassigned() throws Exception {
            var users = createDemoUsers();
            var other = organizationId(users.approverUserId());
            authzJdbc.update(
                    "insert into sys.org_type(code,name) values('TEAM','班组') on conflict(code) do nothing");
            authzJdbc.update(
                    "update sys.org_unit set type_code='TEAM' where id in (?,?)",
                    users.authorOrgId(),
                    other);
            authzJdbc.update(
                    """
                    insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,org_ids,specialty_scope,domain_scope,version)
                    values(?,?,'WRITE',array['ORG_UNIT']::varchar(40)[],'SPECIFIED',array[?]::uuid[],'ALL','ALL',0)
                    """,
                    UUID.randomUUID(),
                    authorRoleId(users),
                    other);
            var task = issue(users, false, true);
            terminal(users, "EX_PHONE");
            var before = pull(Map.of());
            var summary = row(before.get("insp.task"), task).path("fields");
            var plan = UUID.fromString(summary.path("planId").asString());
            var source =
                    authzJdbc.queryForObject(
                            "select definition::text from inspection.plan where id=?",
                            String.class,
                            plan);
            var next = (tools.jackson.databind.node.ObjectNode) objectMapper.readTree(source);
            next.put("execOrgId", other.toString());
            mockMvc.perform(
                            put("/api/v1/inspection/plans/{id}", plan)
                                    .session(login(users.authorUsername(), users.authorPassword()))
                                    .with(csrf())
                                    .contentType("application/json")
                                    .header("Idempotency-Key", UUID.randomUUID())
                                    .content(
                                            objectMapper.writeValueAsBytes(
                                                    Map.of(
                                                            "definition",
                                                            next,
                                                            "version",
                                                            0,
                                                            "pending",
                                                            "REGENERATE"))))
                    .andExpect(status().isOk());
            var after = pull(held(before));
            for (var code : List.of("insp.task", "insp.route", "insp.equip-item")) {
                assertThat(after.get(code).path("rows").isEmpty()).isTrue();
                assertThat(after.get(code).path("deletes").size())
                        .isPositive()
                        .isEqualTo(before.get(code).path("rows").size());
                assertThat(after.get(code).path("deletes").toString()).contains(task.toString());
            }
            assertThat(
                            authzJdbc.queryForObject(
                                    """
                    select count(*) from inspection.task where plan_id=? and exec_org_id=? and status='PENDING'
                    """,
                                    Integer.class,
                                    plan,
                                    other))
                    .isPositive();
            assertThat(
                            authzJdbc.queryForObject(
                                    """
                    select count(*) from sys.syn_tombstone where dataset_code='insp.task' and entity_id=?
                    """,
                                    Integer.class,
                                    task))
                    .isOne();
            var rejected =
                    push(
                            operation(
                                    task,
                                    "insp.task.start",
                                    Map.of("planVersion", 0),
                                    OffsetDateTime.now(clock)));
            assertThat(rejected.path("status").asString()).isEqualTo("REJECTED");
        }
    }

    @Test
    @DisplayName("AC-INSP-015 防爆终端仅收本人岗位的冻结原件，读数随打卡记录变化，设备转移撤回四集")
    void mobileWindows() throws Exception {
        var users = createDemoUsers();
        var task = issue(users, true);
        var now = OffsetDateTime.now(clock);
        authzJdbc.update(
                "update inspection.task set window_start=?,window_end=? where id=?",
                now.minusMinutes(4),
                now.plusMinutes(26),
                task);
        terminal(users, "EX_PHONE");
        authzJdbc.update(
                "update inspection.equip_check_item set name='下版新项',version=version+1 where id=?",
                item);
        authzJdbc.update(
                """
                update inspection.obj_group set name='下版新组',version=version+1
                where id=(select obj_group_id from inspection.task where id=?)
                """,
                task);
        var pages = pull(Map.of());
        var stop = row(pages.get("insp.route"), task).at("/fields/stops/0");
        assertThat(stop.path("nfcUid").asString()).isEqualTo(uid);
        assertThat(stop.path("availableActions").isEmpty()).isTrue();
        assertThat(row(pages.get("insp.route"), task).at("/fields/name").asString())
                .isEqualTo("虚构点检对象");
        var checks = row(pages.get("insp.equip-item"), task).path("fields");
        assertThat(checks.at("/machines/0/items/0/item/name").asString()).isEqualTo("现场备注");
        assertThat(checks.at("/options/phenomena").isEmpty()).isTrue();
        assertThat(checks.toString()).doesNotContain(uid, "sourceStdItemId", "下版新项");
        assertThat(pages.get("insp.last-value").path("rows").isEmpty()).isTrue();
        for (var page : pull(held(pages)).values()) {
            assertThat(page.path("rows").isEmpty()).isTrue();
            assertThat(page.path("deletes").isEmpty()).isTrue();
        }
        assertThat(
                        push(operation(task, "insp.task.start", Map.of("planVersion", 0), now))
                                .path("status")
                                .asString())
                .isEqualTo("APPLIED");
        var point = stop.path("taskPointId").asString();
        var scan = Map.of("planVersion", 0, "seq", 1, "taskPointId", point, "nfcUid", uid);
        assertThat(push(operation(task, "insp.point.checkin", scan, now)).path("status").asString())
                .isEqualTo("APPLIED");
        var reading =
                Map.of(
                        "id",
                        UUID.randomUUID(),
                        "checkItemId",
                        item,
                        "pointCode",
                        "A",
                        "valueInt",
                        0);
        var payload =
                Map.of(
                        "planVersion",
                        0,
                        "seq",
                        1,
                        "taskPointId",
                        point,
                        "machines",
                        List.of(
                                Map.of(
                                        "equipmentId",
                                        equipment,
                                        "state",
                                        "RUNNING",
                                        "readings",
                                        List.of(reading))));
        assertThat(
                        push(operation(task, "insp.record.submit", payload, now))
                                .path("status")
                                .asString())
                .isEqualTo("APPLIED");
        var updated = pull(Map.of());
        assertThat(row(updated.get("insp.route"), task).at("/fields/stops/0").hasNonNull("nfcUid"))
                .isFalse();
        var last = updated.get("insp.last-value").at("/rows/0/fields/readings/0");
        assertThat(last.path("pointCode").asString()).isEqualTo("A");
        assertThat(last.path("valueInt").asInt(-1)).isZero();
        authzJdbc.update(
                "update asset.equipment set unit_id=null, version=version+1 where id=?", equipment);
        var withdrawn = pull(held(updated));
        for (var code : WINDOWS) {
            assertThat(withdrawn.get(code).path("rows").isEmpty()).isTrue();
            assertThat(withdrawn.get(code).path("deletes").size())
                    .isPositive()
                    .isEqualTo(updated.get(code).path("rows").size());
        }
        var stale = push(operation(task, "insp.task.complete", Map.of("planVersion", 0), now));
        assertThat(stale.path("status").asString()).isEqualTo("REJECTED");
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from inspection.task where id=?",
                                String.class,
                                task))
                .isEqualTo("IN_PROGRESS");
    }

    @Test
    @DisplayName("AC-INSP-001 跨页先撤旧号，窗口滑出、重排作废与任务写范围撤回不返旧资料")
    void reconcile() throws Exception {
        var users = createDemoUsers();
        var task = issue(users);
        terminal(users, "EX_PHONE");
        var local = new ArrayList<Object>();
        for (int n = 0; n < 1001; n++) local.add(Map.of("id", UUID.randomUUID(), "version", 0));
        var page = pull(Map.of("insp.task", local)).get("insp.task");
        assertThat(page.path("deletes").size()).isEqualTo(1000);
        assertThat(page.path("rows").isEmpty()).isTrue();
        assertThat(page.path("hasMore").asBoolean()).isTrue();
        var pages = pull(Map.of());
        var input = held(pages);
        var now = OffsetDateTime.now(clock);
        authzJdbc.update(
                "update inspection.task set window_start=?,window_end=? where id=?",
                now.minusHours(4),
                now.minusHours(3),
                task);
        assertThat(pull(input).get("insp.task").path("deletes").toString())
                .contains(task.toString());
        authzJdbc.update(
                """
                update inspection.task set status='CANCELLED',withdrawn_at=?,withdraw_reason='REGENERATE',
                    window_start=?,window_end=?,version=version+1 where id=?
                """,
                now,
                now.minusMinutes(1),
                now.plusMinutes(1),
                task);
        var cancelled = pull(input);
        for (var code : List.of("insp.task", "insp.route", "insp.equip-item"))
            assertThat(cancelled.get(code).path("deletes").toString()).contains(task.toString());
        authzJdbc.update(
                """
                update sys.auth_scope_rule set access='READ' where role_id=? and 'INSP_TASK'=any(doc_types)
                """,
                authorRoleId(users));
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        terminal(users, "EX_PHONE");
        var denied = pull(input);
        assertThat(denied.get("insp.task").path("rows").isEmpty()).isTrue();
        assertThat(denied.get("insp.task").path("deletes").size())
                .isEqualTo(pages.get("insp.task").path("rows").size());
    }

    @Test
    @DisplayName("AC-INSP-002、007、008 同号重投、未打卡拒绝、补交保留漏检与漏项，默认不扣分")
    void lateSubmission() throws Exception {
        var users = createDemoUsers();
        var task = issue(users);
        var point =
                authzJdbc.queryForObject(
                        "select id from inspection.task_point where task_id=?", UUID.class, task);
        var now = OffsetDateTime.now(clock);
        authzJdbc.update(
                "update inspection.task set window_start=?,window_end=? where id=?",
                now.minusMinutes(35),
                now.minusMinutes(5),
                task);
        assessments.expire(task);
        assessments.expire(task);
        terminal(users, "EX_PHONE");
        var start = operation(task, "insp.task.start", Map.of("planVersion", 0), now);
        assertThat(push(start).path("status").asString()).isEqualTo("APPLIED");
        assertThat(push(start).path("status").asString()).isEqualTo("DUPLICATE");
        var reading = Map.of("id", UUID.randomUUID(), "checkItemId", item, "valueText", "模拟记录");
        var payload =
                Map.of(
                        "planVersion",
                        0,
                        "seq",
                        1,
                        "taskPointId",
                        point,
                        "machines",
                        List.of(
                                Map.of(
                                        "equipmentId",
                                        equipment,
                                        "state",
                                        "RUNNING",
                                        "readings",
                                        List.of(reading))));
        assertThat(
                        push(operation(task, "insp.record.submit", payload, now))
                                .path("code")
                                .asString())
                .isEqualTo("INSP-006");
        var scan = Map.of("planVersion", 0, "seq", 1, "taskPointId", point, "nfcUid", uid);
        assertThat(push(operation(task, "insp.point.checkin", scan, now)).path("status").asString())
                .isEqualTo("APPLIED");
        var submit = operation(task, "insp.record.submit", payload, now);
        assertThat(push(submit).path("status").asString()).isEqualTo("APPLIED");
        assertThat(push(submit).path("status").asString()).isEqualTo("DUPLICATE");
        assertThat(
                        push(operation(task, "insp.task.complete", Map.of("planVersion", 0), now))
                                .path("status")
                                .asString())
                .isEqualTo("APPLIED");
        assertThat(
                        authzJdbc.queryForList(
                                """
                select kind from inspection.assessment where task_id=? order by assessed_at,kind='MISSED' desc
                """,
                                String.class,
                                task))
                .containsExactly("MISSED", "COMPLETED_LATE");
        assertThat(
                        authzJdbc.queryForObject(
                                """
                select jsonb_array_length(missed_items) from inspection.assessment where task_id=? and kind='MISSED'
                """,
                                Integer.class,
                                task))
                .isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from inspection.record where task_id=?",
                                Integer.class,
                                task))
                .isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from inspection.penalty where task_id=?",
                                Integer.class,
                                task))
                .isZero();
        var session = login(users.authorUsername(), users.authorPassword());
        var response =
                mockMvc.perform(
                                get("/api/v1/inspection/tasks/{id}/execution", task)
                                        .session(session))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        assertThat(
                        objectMapper
                                .readTree(response.getContentAsByteArray())
                                .path("assessments")
                                .size())
                .isEqualTo(2);
        assertThat(response.getContentAsString()).doesNotContain(uid);
    }
}
