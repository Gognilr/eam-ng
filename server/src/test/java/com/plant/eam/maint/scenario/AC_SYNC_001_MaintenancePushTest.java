package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.maint.support.MaintFixture;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.sync.app.SyncContracts.*;
import com.plant.eam.sync.app.SyncService;
import java.time.OffsetDateTime;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

// 在嵌入式 PostgreSQL 的 JVM 退出钩子停库前，让调度器完成收尾。
@DemoIntegrationTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("AC-SYNC-001 内部维修原实物补传")
class AC_SYNC_001_MaintenancePushTest extends MaintFixture {
    @Autowired SyncService sync;
    @MockitoBean MobileIdentityApi identity;
    @MockitoBean com.plant.eam.maint.spi.WorkEvidence gate;
    UUID device;
    UserPrincipal user;
    OperationCommand cmd;

    @BeforeEach
    void setup() throws Exception {
        setupActor();
        configure();
        publish(
                "MAINT_STAGE",
                Map.of(
                        "TERRITORY_CONFIRM",
                        false,
                        "EVALUATION",
                        true,
                        "APPROVAL",
                        true,
                        "ACCEPTANCE",
                        true));
        device = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.iam_device (id,device_no,name,device_kind,mode,owner_org_id,status) values(?,?,'虚构平板','EX_PAD','SHARED',?,'ACTIVE')",
                device,
                "TERM-" + device.toString().substring(0, 8),
                unit);
        var terminal =
                new MobileIdentityApi.MobileTerminal(
                        device, "test", "EX_PAD", "SHARED", unit, null, "ACTIVE");
        when(identity.currentTerminal()).thenReturn(terminal);
        when(identity.currentUserWithinTerminalScope()).thenReturn(true);
        user = principal(users.authorUserId(), device);
        cmd = command("maint.wo.report", old, report());
    }

    UserPrincipal principal(UUID uid, UUID dev) {
        return new UserPrincipal(
                uid,
                personId(uid),
                organizationId(uid),
                "fiction",
                false,
                1,
                List.of(),
                dev,
                "QR_PIN",
                "EX_PAD",
                "SHARED");
    }

    OperationCommand command(String type, UUID id, Map<String, Object> data) {
        return new OperationCommand(
                UUID.randomUUID(),
                1,
                type,
                id,
                objectMapper.valueToTree(data),
                List.of(),
                OffsetDateTime.now(clock));
    }

    OperationResult push(OperationCommand c) {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
        try {
            return sync.push(new PushCommand(List.of(c))).results().getFirst();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    long orders() {
        return authzJdbc.queryForObject(
                "select count(*) from maint.work_order where equipment_id=?", Long.class, old);
    }

    @Test
    @DisplayName("AC-SYNC-001 维修报修双交与丢响应只提交一次，换人、异载荷、撤权均不泄露")
    void once() throws Exception {
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            java.util.concurrent.Callable<String> task =
                    () -> {
                        barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        return push(cmd).status();
                    };
            var one = pool.submit(task);
            var two = pool.submit(task);
            assertThat(List.of(one.get(), two.get()))
                    .containsExactlyInAnyOrder("APPLIED", "DUPLICATE");
        }
        assertThat(orders()).isOne();
        assertThat(push(cmd).originalStatus()).isEqualTo("APPLIED");
        var receipt =
                authzJdbc.queryForMap(
                        "select r.wo_id,w.doc_no,w.status,w.version from maint.sync_receipt r join maint.work_order w on w.id=r.wo_id join sys.syn_op_log l on l.op_id=r.op_id and l.request_sha256=r.request_sha256 and l.user_id=r.user_id and l.device_id=r.device_id where r.op_id=?",
                        cmd.opId());
        assertThat(receipt.get("status")).isEqualTo("PENDING_EVALUATION");
        assertThat(receipt.get("version")).isEqualTo(1);
        assertThat(push(cmd).message()).contains((String) receipt.get("doc_no"));
        var wrong = report();
        wrong.put("symptom", "异载荷");
        assertThat(
                        push(new OperationCommand(
                                        cmd.opId(),
                                        1,
                                        cmd.operationCode(),
                                        old,
                                        objectMapper.valueToTree(wrong),
                                        List.of(),
                                        cmd.deviceTime()))
                                .status())
                .isEqualTo("REJECTED");
        var first = user;
        user = principal(users.approverUserId(), device);
        assertThat(push(cmd).originalStatus()).isNull();
        user = first;
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and 'WO'=any(doc_types)", role);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        assertThat(push(cmd).message()).isNull();
        assertThat(orders()).isOne();
    }

    @Test
    @DisplayName("AC-SYNC-001 错误归属被拒后重放仍为原拒绝，未核附件不得静默吞掉")
    void reject() {
        var data = report();
        data.put("installationId", UUID.randomUUID());
        var rejected = command("maint.wo.report", old, data);
        assertThat(push(rejected).status()).isEqualTo("REJECTED");
        assertThat(push(rejected).originalStatus()).isEqualTo("REJECTED");
        assertThat(
                        push(new OperationCommand(
                                        cmd.opId(),
                                        1,
                                        cmd.operationCode(),
                                        old,
                                        cmd.payload(),
                                        List.of(UUID.randomUUID()),
                                        cmd.deviceTime()))
                                .status())
                .isEqualTo("REJECTED");
        assertThat(orders()).isZero();
    }

    @Test
    @DisplayName("AC-SYNC-004 旧时间无离线证明拒绝，前置未达等待")
    void offline() {
        var oldCmd =
                new OperationCommand(
                        cmd.opId(),
                        1,
                        cmd.operationCode(),
                        old,
                        cmd.payload(),
                        List.of(),
                        cmd.deviceTime().minusDays(3));
        assertThat(push(oldCmd).code()).isEqualTo("SYNC-001");
        var data = report();
        data.put("prerequisiteOpId", UUID.randomUUID());
        assertThat(push(command("maint.wo.report", old, data)).status()).isEqualTo("RETRY");
        assertThat(orders()).isZero();
    }

    UUID attempt(String hash) {
        UUID attempt = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.syn_op_attempt(id,op_id,attempt_no,user_id,device_id,device_kind,request_sha256,op_type,entity_id,device_seq,auth_method,device_time,received_at,time_suspect) values(?,?,1,?,?,'EX_PAD',?,?,?,1,'QR_PIN',?,current_timestamp,false)",
                attempt,
                cmd.opId(),
                user.userId(),
                device,
                hash,
                cmd.operationCode(),
                old,
                cmd.deviceTime());
        return attempt;
    }

    int review(
            org.springframework.mock.web.MockHttpSession session,
            UUID attempt,
            int version,
            String finding)
            throws Exception {
        return mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                                        "/api/v1/sync/reviews/"
                                                + attempt
                                                + "/actions/"
                                                + (version == 0 ? "propose" : "confirm"))
                                .session(session)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "decision",
                                                        finding,
                                                        "version",
                                                        version,
                                                        "evidence",
                                                        "虚构业务记录复查"))))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    @Test
    @DisplayName("AC-SYNC-003 隔离重建待核状态，双人只能确认真实版本动作，缺证、矛盾、撤权不放行")
    void reconcile() throws Exception {
        var proposer = createDemoUsers();
        var confirmer = createDemoUsers();
        for (var member : List.of(proposer, confirmer)) {
            for (var code :
                    List.of(
                            "sync:review:propose",
                            "sync:review:confirm",
                            "maint:wo:view",
                            "asset:equipment:view",
                            "asset:location:view"))
                grantUserPermission(member.authorUserId(), code);
            for (var type : List.of("EQUIPMENT", "ASSET_LOCATION", "WO"))
                authzJdbc.update(
                        "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,version) values(uuidv7(),?,'READ',ARRAY[?]::varchar(40)[],'ALL',0)",
                        authorRoleId(member),
                        type);
        }
        var first = login(proposer.authorUsername(), proposer.authorPassword());
        var second = login(confirmer.authorUsername(), confirmer.authorPassword());
        UUID id = draft();
        ok(id, "submit", 0, Map.of());
        String hash = "a".repeat(64);
        var attempt = attempt(hash);
        assertThat(review(first, attempt, 0, "RETRY")).isEqualTo(404);
        authzJdbc.update(
                "insert into maint.sync_receipt(op_id,user_id,device_id,op_type,request_sha256,entity_id,equipment_id,wo_id,action_version,file_ids,created_at) values(?,?,?,?,?,?,?,?,1,array[]::uuid[],current_timestamp)",
                cmd.opId(),
                user.userId(),
                device,
                cmd.operationCode(),
                hash,
                old,
                old,
                id);
        assertThat(review(first, attempt, 0, "RETRY")).isEqualTo(409);
        assertThat(review(first, attempt, 0, "REJECTED")).isEqualTo(409);
        assertThat(review(first, attempt, 0, "APPLIED")).isEqualTo(200);
        assertThat(review(first, attempt, 1, "APPLIED")).isEqualTo(404);
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and 'WO'=any(doc_types)",
                authorRoleId(confirmer));
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        assertThat(review(second, attempt, 1, "APPLIED")).isEqualTo(404);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,version) values(uuidv7(),?,'READ',ARRAY['WO']::varchar(40)[],'ALL',0)",
                authorRoleId(confirmer));
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        assertThat(review(second, attempt, 1, "APPLIED")).isEqualTo(200);
        assertThat(orders()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.syn_op_log where op_id=?",
                                String.class,
                                cmd.opId()))
                .isEqualTo("APPLIED");
    }

    @Test
    @DisplayName("AC-SYNC-001 创建后提交失败全事务回滚，原号待核不能重建")
    void uncertain() {
        publish("MAINT_PROJECT_BOUNDARY", Map.of("action", "FORCE"));
        assertThat(push(cmd).status()).isEqualTo("PENDING_REVIEW");
        assertThat(orders()).isZero();
        publish("MAINT_PROJECT_BOUNDARY", Map.of("action", "NONE"));
        assertThat(push(cmd).status()).isEqualTo("PENDING_REVIEW");
        assertThat(orders()).isZero();
    }

    @Test
    @DisplayName("AC-MAINT-018 接单同号重放、不同人不可冒领，异号过期版本与迟传完工不复活取消单")
    void takeAndCancel() throws Exception {
        configure();
        var id = pending();
        var take = command("maint.wo.take", id, Map.of("version", 4));
        assertThat(push(take).status()).isEqualTo("APPLIED");
        assertThat(push(take).originalStatus()).isEqualTo("APPLIED");
        var actor = user;
        user = principal(users.approverUserId(), device);
        assertThat(push(take).originalStatus()).isNull();
        user = actor;
        assertThat(push(command("maint.wo.take", id, Map.of("version", 4))).status())
                .isEqualTo("REJECTED");
        assertThat(push(command("maint.wo.start", id, Map.of("version", 5))).status())
                .isEqualTo("REJECTED");
        ok(id, "cancel", 5, Map.of("reason", "已取消"));
        var late = command("maint.wo.complete", id, Map.of("version", 6, "record", record()));
        assertThat(push(late).status()).isEqualTo("REJECTED");
        assertThat(push(late).originalStatus()).isEqualTo("REJECTED");
        assertThat(getOrder(id).path("status").asText()).isEqualTo("CANCELLED");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=?",
                                Long.class,
                                id))
                .isZero();
    }

    Map<String, Object> record() {
        return Map.of(
                "part",
                "密封",
                "mode",
                "泄漏",
                "cause",
                "老化",
                "measure",
                "更换",
                "techStatus",
                "GOOD",
                "repairResult",
                "FULL");
    }

    @Test
    @DisplayName("AC-MAINT-018 过程前置限原人原端原单，已核完工重放不多写")
    void records() throws Exception {
        configure();
        var id = pending();
        var take = command("maint.wo.take", id, Map.of("version", 4));
        assertThat(push(take).status()).isEqualTo("APPLIED");
        var proof =
                new com.plant.eam.maint.spi.WorkEvidence.Proof(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        null,
                        java.math.BigDecimal.ZERO,
                        0L,
                        List.of(),
                        null);
        when(gate.verified(any())).thenReturn(Optional.of(proof));
        ok(id, "start", 5, Map.of());
        var unrelated = pending();
        var other = command("maint.wo.take", unrelated, Map.of("version", 4));
        assertThat(push(other).status()).isEqualTo("APPLIED");
        var foreign =
                command(
                        "maint.wo.log",
                        id,
                        Map.of("version", 6, "reason", "错误来源", "prerequisiteOpId", other.opId()));
        assertThat(push(foreign).status()).isEqualTo("REJECTED");
        var log =
                command(
                        "maint.wo.log",
                        id,
                        Map.of("version", 6, "reason", "现场排查", "prerequisiteOpId", take.opId()));
        var finish =
                command(
                        "maint.wo.complete",
                        id,
                        Map.of("version", 7, "record", record(), "prerequisiteOpId", log.opId()));
        assertThat(push(finish).status()).isEqualTo("RETRY");
        assertThat(push(log).status()).isEqualTo("APPLIED");
        assertThat(push(log).originalStatus()).isEqualTo("APPLIED");
        assertThat(push(finish).status()).isEqualTo("APPLIED");
        assertThat(push(finish).originalStatus()).isEqualTo("APPLIED");
        assertThat(getOrder(id).path("status").asText()).isEqualTo("PENDING_ACCEPTANCE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=? and action in ('complete','log')",
                                Long.class,
                                id))
                .isEqualTo(2);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.sync_receipt where wo_id=?",
                                Long.class,
                                id))
                .isEqualTo(3);
    }

    tools.jackson.databind.JsonNode postAction(String path, Map<String, Object> body, int status)
            throws Exception {
        var result =
                mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                                        "/api/v1/asset/" + path)
                                .session(session)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(objectMapper.writeValueAsString(body)));
        assertThat(result.andReturn().getResponse().getStatus()).isEqualTo(status);
        return read(result);
    }

    @Test
    @DisplayName("AC-MAINT-018 V07/V11 同一位号零点换装，原泵迟传、接单、执行与验收，重放不改后任")
    void handover() throws Exception {
        for (String permission :
                List.of("asset:change:view", "asset:change:apply", "asset:change:execute"))
            grantUserPermission(users.authorUserId(), permission);
        grantUserPermission(users.approverUserId(), "sys:flow:admin");
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,version) values(uuidv7(),?,'WRITE',ARRAY['EQUIP_CHANGE']::varchar(40)[],'ALL',0)",
                role);
        authzJdbc.update(
                "insert into sys.cfg_number_rule(code,name,segments,enabled) values('EQUIP_CHANGE','设备变动',cast(? as jsonb),true) on conflict(code) do nothing",
                "[{\"type\":\"TEXT\",\"value\":\"BD-\"},{\"type\":\"DATE\",\"format\":\"yyyy\"},{\"type\":\"TEXT\",\"value\":\"-\"},{\"type\":\"SEQ\",\"width\":4,\"reset\":\"YEAR\"}]");
        session = login(users.authorUsername(), users.authorPassword());
        // 在本用例的隔离夹具中恢复至换装发生前。报修请求已在 setup 按原安装构造。
        authzJdbc.update("update asset.install_hist set removed_at=null where id=?", hist);
        authzJdbc.update(
                "update asset.equipment e set location_id=l.id,tag_no=l.tag_no from asset.location l where e.id=? and l.id=?",
                old,
                tag);
        UUID spare = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,owner_org_id) select ?,?,'替换泵',class_id,specialty_code,domain_code,'STANDBY',owner_org_id from asset.equipment where id=?",
                spare,
                "EQ" + codes.incrementAndGet(),
                old);
        var pair =
                postAction(
                        "replacements",
                        Map.of(
                                "originalId",
                                old,
                                "replacementId",
                                spare,
                                "locationId",
                                tag,
                                "originalVersion",
                                0,
                                "replacementVersion",
                                0,
                                "reason",
                                "异常替换"),
                        201);
        for (String key : List.of("removeId", "installId")) {
            var leg = UUID.fromString(pair.path(key).asText());
            postAction("changes/" + leg + "/actions/submit", Map.of("version", 0), 200);
            var reviewer = login(users.approverUsername(), users.approverPassword());
            approve(reviewer, pendingTaskId(users.approverUserId()));
            org.awaitility.Awaitility.await()
                    .until(() -> pendingTaskId(users.approverUserId()) != null);
            approve(reviewer, pendingTaskId(users.approverUserId()));
            org.awaitility.Awaitility.await()
                    .untilAsserted(
                            () ->
                                    assertThat(
                                                    authzJdbc.queryForObject(
                                                            "select status from asset.equipment_change where id=?",
                                                            String.class,
                                                            leg))
                                            .isEqualTo("APPROVED"));
        }
        postAction(
                "replacements/" + pair.path("removeId").asText() + "/actions/execute",
                Map.of(
                        "removeVersion",
                        2,
                        "installVersion",
                        2,
                        "executedAt",
                        "2020-01-02T00:00:00+08:00"),
                200);
        var next =
                authzJdbc.queryForMap(
                        "select id,location_id,version,use_status from asset.equipment where id=?",
                        spare);
        assertThat(next.get("location_id")).isEqualTo(tag);
        publish(
                "MAINT_STAGE",
                Map.of(
                        "TERRITORY_CONFIRM",
                        true,
                        "EVALUATION",
                        true,
                        "APPROVAL",
                        false,
                        "ACCEPTANCE",
                        true));
        assertThat(push(cmd).status()).isEqualTo("APPLIED");
        assertThat(push(cmd).originalStatus()).isEqualTo("APPLIED");
        UUID id =
                authzJdbc.queryForObject(
                        "select wo_id from maint.sync_receipt where op_id=?",
                        UUID.class,
                        cmd.opId());
        ok(id, "territory-confirm", 1, Map.of("needShutdown", false));
        ok(id, "evaluate", 2, Map.of("repairMode", "SELF", "estCostTotal", 0, "estimatedHours", 2));
        ok(id, "dispatch", 3, Map.of("execOrgId", unit));
        var take =
                command("maint.wo.take", id, Map.of("version", 4, "prerequisiteOpId", cmd.opId()));
        assertThat(push(take).status()).isEqualTo("APPLIED");
        var evidence =
                new com.plant.eam.maint.spi.WorkEvidence.Proof(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        java.math.BigDecimal.ZERO,
                        0L,
                        List.of(),
                        List.of(4, 4, 4, 4));
        when(gate.verified(any())).thenReturn(Optional.of(evidence));
        ok(id, "start", 5, Map.of());
        var log =
                command(
                        "maint.wo.log",
                        id,
                        Map.of("version", 6, "reason", "检查旧泵", "prerequisiteOpId", take.opId()));
        assertThat(push(log).status()).isEqualTo("APPLIED");
        var finish =
                command(
                        "maint.wo.complete",
                        id,
                        Map.of("version", 7, "record", record(), "prerequisiteOpId", log.opId()));
        assertThat(push(finish).status()).isEqualTo("APPLIED");
        session = local();
        ok(id, "feedback", 8, Map.of("reason", "核对原泵"));
        session = local();
        var confirm = Map.<String, Object>of("reason", "原泵验收通过");
        ok(id, "accept", 9, confirm);
        ok(id, "accept", 9, confirm);
        for (var operation : List.of(cmd, take, log, finish))
            assertThat(push(operation).originalStatus()).isEqualTo("APPLIED");
        assertThat(orders()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=? and event_type='REPAIR'",
                                Long.class,
                                old))
                .isOne();
        assertThat(
                        authzJdbc.queryForMap(
                                "select id,location_id,version,use_status from asset.equipment where id=?",
                                spare))
                .isEqualTo(next);
        assertThat(
                        authzJdbc.queryForObject(
                                "select equipment_id from asset.install_hist where location_id=? and removed_at is null",
                                UUID.class,
                                tag))
                .isEqualTo(spare);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_execution where wo_id=? and action='accept'",
                                Long.class,
                                id))
                .isOne();
        assertThat(getOrder(id).path("installationId").asText()).isEqualTo(hist.toString());
    }

    @Test
    @DisplayName("AC-MAINT-018 同一版本异操作号并发只接一次，跨终端、附件及开工伪造均不得冒用")
    void competingOperations() throws Exception {
        configure();
        var id = pending();
        var first = command("maint.wo.take", id, Map.of("version", 4));
        var second = command("maint.wo.take", id, Map.of("version", 4));
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            var calls =
                    List.of(first, second).stream()
                            .map(
                                    operation ->
                                            pool.submit(
                                                    () -> {
                                                        barrier.await(
                                                                10,
                                                                java.util.concurrent.TimeUnit
                                                                        .SECONDS);
                                                        return push(operation);
                                                    }))
                            .toList();
            var a = calls.getFirst().get();
            var b = calls.getLast().get();
            assertThat(List.of(a.status(), b.status()))
                    .containsExactlyInAnyOrder("APPLIED", "REJECTED");
            var winner = a.status().equals("APPLIED") ? first : second;
            assertThat(
                            push(new OperationCommand(
                                            UUID.randomUUID(),
                                            1,
                                            "maint.wo.log",
                                            id,
                                            objectMapper.valueToTree(
                                                    Map.of("version", 5, "reason", "附件待核")),
                                            List.of(UUID.randomUUID()),
                                            OffsetDateTime.now(clock)))
                                    .status())
                    .isEqualTo("REJECTED");
            UUID nextDevice = UUID.randomUUID();
            authzJdbc.update(
                    "insert into sys.iam_device (id,device_no,name,device_kind,mode,owner_org_id,status) values(?,?,'另一平板','EX_PAD','SHARED',?,'ACTIVE')",
                    nextDevice,
                    "TERM-" + nextDevice.toString().substring(0, 8),
                    unit);
            when(identity.currentTerminal())
                    .thenReturn(
                            new MobileIdentityApi.MobileTerminal(
                                    nextDevice, "test", "EX_PAD", "SHARED", unit, null, "ACTIVE"));
            user = principal(users.authorUserId(), nextDevice);
            assertThat(push(winner).status()).isEqualTo("REJECTED");
        }
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(5);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.sync_receipt where wo_id=?",
                                Long.class,
                                id))
                .isOne();
    }
}
