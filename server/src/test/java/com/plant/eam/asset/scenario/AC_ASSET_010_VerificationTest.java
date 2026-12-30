package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.asset.app.EquipmentMasterReviews;
import com.plant.eam.asset.app.VerificationCommandService;
import com.plant.eam.asset.app.VerificationCommandService.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.lifecycle.api.ActionInfo;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.*;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@DisplayName("AC-ASSET-010 现场核对与主档原人办理")
class AC_ASSET_010_VerificationTest extends EquipmentUpdateFixture {
    @Autowired VerificationCommandService service;
    @Autowired EquipmentMasterReviews reviews;
    UUID verifier, editor;
    MockHttpSession field;
    Target target;
    Instant at;
    Proposal name = new Proposal("核对后", null, null, null, null);
    Proposal mixed = new Proposal("核对后", null, "现场编号", "SEALED", null);

    @BeforeEach
    void setup() throws Exception {
        fixture(true);
        var users = createDemoUsers();
        verifier = users.authorUserId();
        authzJdbc.update(
                """
           insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version)
           values(?,?,'READ',ARRAY['EQUIPMENT','ASSET_LOCATION','ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0)
        """,
                UUID.randomUUID(),
                authorRoleId(users));
        for (String key :
                List.of(
                        "asset:equipment:view",
                        "asset:location:view",
                        "asset:class:view",
                        "asset:verify:submit",
                        "asset:verify:review")) grantUserPermission(verifier, key);
        field = login(users.authorUsername(), users.authorPassword());
        editor = as(session);
        grantUserPermission(editor, "asset:verify:review");
        grantUserPermission(editor, "asset:class:view");
        target = new Target(equipment, 0, null, null, null);
        at = clock.instant().truncatedTo(ChronoUnit.MICROS).minusSeconds(1);
        as(field);
    }

    UUID as(MockHttpSession who) {
        var context = (SecurityContext) who.getAttribute("SPRING_SECURITY_CONTEXT");
        SecurityContextHolder.setContext(context);
        return ((UserPrincipal) context.getAuthentication().getPrincipal()).userId();
    }

    void revoke(UUID user, String permission) {
        authzJdbc.update(
                """
         delete from sys.auth_role_permission where permission_code=? and role_id in
         (select r.role_id from sys.iam_user u join sys.org_person_post p on u.person_id=p.person_id
         join sys.auth_post_role r on r.post_id=p.post_id where u.id=?)
        """,
                permission,
                user);
    }

    Submission request(Result result, Proposal proposed) {
        return new Submission(UUID.randomUUID(), target, result, proposed, at);
    }

    View submit(Proposal proposed) {
        as(field);
        var view = service.submit(request(Result.MISMATCH, proposed));
        as(session);
        return view;
    }

    void error(int status, Runnable command) {
        assertThatThrownBy(command::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(status));
    }

    Map<String, Object> device() {
        return authzJdbc.queryForMap("select * from asset.equipment where id=?", equipment);
    }

    int audits(UUID id) {
        return authzJdbc.queryForObject(
                "select count(*) from sys.aud_log where doc_id=? and category='BUSINESS'",
                Integer.class,
                id);
    }

    List<String> actions(UUID id) {
        return service.get(id).availableActions().stream().map(ActionInfo::code).toList();
    }

    UUID install() {
        UUID place = UUID.randomUUID(), installation = UUID.randomUUID();
        String code = code();
        var owner = organizationId(editor);
        authzJdbc.update(
                """
            insert into asset.location(id,path,depth,node_type,code,tag_no,name,owner_org_id,effective_owner_org_id)
            values(?,?,1,'TAG',?,?,'虚构泵位',?,?)
        """,
                place,
                "/" + place + "/",
                code,
                code,
                owner,
                owner);
        authzJdbc.update(
                "update asset.equipment set location_id=?,tag_no=?,owner_org_id=? where id=?",
                place,
                code,
                owner,
                equipment);
        authzJdbc.update(
                "insert into asset.install_hist(id,equipment_id,location_id,installed_at) values(?,?,?,?)",
                installation,
                equipment,
                place,
                at.minusSeconds(3600).atOffset(ZoneOffset.UTC));
        target = new Target(equipment, 0, place, 0, installation);
        return place;
    }

    void locationRead() {
        grantUserPermission(editor, "asset:location:view");
        authzJdbc.update(
                """
            insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version)
            values(?,?,'READ',ARRAY['ASSET_LOCATION']::varchar(40)[],'ALL','ALL','ALL',0)
        """,
                UUID.randomUUID(),
                role);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
    }

    @Test
    @DisplayName("AC-ASSET-010 有权的另一人确认名称才改档，原值、意见、两次时间、操作人与历史均可追溯")
    void ordinary() {
        var old = device();
        var input = request(Result.MISMATCH, name);
        var pending = service.submit(input);
        UUID id = pending.id();
        assertThat(pending.status()).isEqualTo("PENDING");
        assertThat(pending.original().name()).isEqualTo("原设备");
        assertThat(pending.submission()).isEqualTo(input);
        assertThat(pending.verifierId()).isEqualTo(verifier);
        assertThat(pending.receivedAt()).isAfter(at);
        assertThat(service.submit(input).id()).isEqualTo(id);
        assertThat(actions(id)).isEmpty();
        error(403, () -> service.apply(id, 0, "自己确认"));
        error(403, () -> service.reject(id, 0, "自己驳回"));
        error(
                409,
                () ->
                        service.submit(
                                new Submission(input.opId(), target, Result.MISMATCH, mixed, at)));
        assertThat(device()).isEqualTo(old);
        as(session);
        assertThat(actions(id)).containsExactlyInAnyOrder("apply", "reject");
        error(409, () -> service.apply(id, 1, "旧版"));
        var done = service.apply(id, 0, "与铭牌一致");
        assertThat(done.status()).isEqualTo("APPLIED");
        assertThat(done.appliedVersion()).isEqualTo(1);
        assertThat(done.reviewedBy()).isEqualTo(editor);
        assertThat(done.reviewComment()).isEqualTo("与铭牌一致");
        assertThat(done.reviewedAt()).isNotNull();
        assertThat(done.original().name()).isEqualTo("原设备");
        assertThat(actions(id)).isEmpty();
        error(409, () -> service.apply(id, 0, "重复"));
        assertThat(device())
                .containsEntry("name", "核对后")
                .containsEntry("version", 1)
                .containsEntry("updated_by", editor)
                .containsEntry("attr_version_id", oldVersion);
        assertThat(audits(id)).isEqualTo(2);
        assertThat(audits(equipment)).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select jsonb_array_length(diff) from sys.aud_change_log where entity_type='EQUIPMENT' and entity_id=?",
                                Integer.class,
                                equipment))
                .isGreaterThanOrEqualTo(2);
        var fields =
                authzJdbc.queryForList(
                        """
              select d->>'field' as field_name,d->>'old' as before_value,d->>'new' as after_value
              from sys.aud_change_log h cross join lateral jsonb_array_elements(h.diff) d
              where entity_type='EQUIPMENT' and entity_id=? and changed_by=?
              """,
                        equipment,
                        editor);
        assertThat(fields)
                .containsExactlyInAnyOrder(
                        Map.of("field_name", "name", "before_value", "原设备", "after_value", "核对后"),
                        Map.of("field_name", "version", "before_value", "0", "after_value", "1"));
    }

    @Test
    @DisplayName("一致、现场未找到、多出和状态差异均不调状态、换装或建档，多出须有可见位置")
    void evidenceOnly() {
        var place = install();
        locationRead();
        var old = device();
        int count = authzJdbc.queryForObject("select count(*) from asset.equipment", Integer.class);
        error(400, () -> service.submit(request(Result.EXTRA, null)));
        error(400, () -> service.submit(request(Result.MATCH, name)));
        error(400, () -> service.submit(request(Result.NOT_FOUND, mixed)));
        error(400, () -> service.submit(request(Result.MISMATCH, null)));
        error(
                400,
                () ->
                        service.submit(
                                request(
                                        Result.MISMATCH,
                                        new Proposal("原设备", null, null, null, null))));
        error(
                400,
                () ->
                        service.submit(
                                request(
                                        Result.MISMATCH,
                                        new Proposal(null, null, null, "INVALID", null))));
        for (var result : List.of(Result.MATCH, Result.NOT_FOUND, Result.MISMATCH, Result.EXTRA)) {
            as(field);
            if (result == Result.EXTRA) target = new Target(null, null, place, 0, null);
            var input =
                    request(
                            result,
                            result == Result.MISMATCH
                                    ? new Proposal(null, null, null, "SEALED", "BAD")
                                    : null);
            var v = service.submit(input);
            as(session);
            var applied = service.apply(v.id(), 0, null);
            assertThat(applied.status()).isEqualTo("CONFIRMED");
            assertThat(applied.submission()).isEqualTo(input);
            assertThat(applied.appliedVersion()).isNull();
            assertThat(applied.reviewId()).isNull();
        }
        as(field);
        target = new Target(null, null, null, null, null);
        error(400, () -> service.submit(request(Result.EXTRA, null)));
        target = new Target(null, null, UUID.randomUUID(), 0, null);
        error(404, () -> service.submit(request(Result.EXTRA, null)));
        assertThat(device()).isEqualTo(old);
        assertThat(authzJdbc.queryForObject("select count(*) from asset.equipment", Integer.class))
                .isEqualTo(count);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.install_hist where equipment_id=? and removed_at is null",
                                Integer.class,
                                equipment))
                .isOne();
        assertThat(audits(equipment)).isZero();
    }

    @Test
    @DisplayName("无提交、无写权、无位置查看或无位置范围不能借复核查看或改档")
    void scopes() {
        install();
        var v = submit(name);
        error(403, () -> service.submit(request(Result.MATCH, null)));
        error(404, () -> service.get(v.id()));
        grantUserPermission(editor, "asset:location:view");
        error(404, () -> service.reject(v.id(), 0, "越界"));
        assertThat(service.list()).extracting(View::id).doesNotContain(v.id());
        locationRead();
        assertThat(service.list()).extracting(View::id).contains(v.id());
        revoke(editor, "asset:equipment:edit");
        assertThat(actions(v.id())).containsExactly("reject");
        error(403, () -> service.apply(v.id(), 0, null));
        error(400, () -> service.reject(v.id(), 0, " "));
        var rejected = service.reject(v.id(), 0, "需复查");
        assertThat(rejected.status()).isEqualTo("REJECTED");
        assertThat(rejected.reviewComment()).isEqualTo("需复查");
        assertThat(device()).containsEntry("version", 0);
        revoke(editor, "asset:verify:review");
        error(403, () -> service.list());
        error(403, () -> service.get(v.id()));
    }

    @Test
    @DisplayName("原安装即使同设备同位置重装也已失效，确认和驳回均不能动原单")
    void installationDrift() {
        var place = install();
        locationRead();
        var v = submit(name);
        authzJdbc.update(
                "update asset.install_hist set removed_at=? where id=?",
                at.atOffset(ZoneOffset.UTC),
                target.installationId());
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at) values(?,?,?)",
                equipment,
                place,
                at.atOffset(ZoneOffset.UTC));
        assertThat(actions(v.id())).isEmpty();
        error(409, () -> service.apply(v.id(), 0, null));
        error(409, () -> service.reject(v.id(), 0, "复查"));
        as(field);
        error(409, () -> service.submit(request(Result.MATCH, null)));
        assertThat(audits(v.id())).isOne();
        assertThat(device()).containsEntry("version", 0);
    }

    @Test
    @DisplayName("即使设备版本被保留也要核对原值，设备跨域后详情、列表和动作均不可见")
    void changedEquipment() {
        var v = submit(name);
        authzJdbc.update("update asset.equipment set name='别处修改' where id=?", equipment);
        error(409, () -> service.apply(v.id(), 0, null));
        authzJdbc.update(
                "update asset.equipment set name='原设备',version=version+1 where id=?", equipment);
        error(409, () -> service.reject(v.id(), 0, "复核"));
        authzJdbc.update("update asset.equipment set domain_code='OTHER' where id=?", equipment);
        error(404, () -> service.get(v.id()));
        error(404, () -> service.apply(v.id(), 0, null));
        assertThat(service.list()).extracting(View::id).doesNotContain(v.id());
        assertThat(audits(v.id())).isOne();
    }

    @Test
    @DisplayName("同内容两张单不串用，普通 PUT 不得借批，原申请人按原版一次办理，状态不附带写入")
    void linkedApproval() throws Exception {
        prepareReview();
        var first = submit(mixed);
        var second = submit(mixed);
        var before = device();
        var a = service.apply(first.id(), 0, "核对铭牌");
        var b = service.apply(second.id(), 0, "另一次核对");
        assertThat(a.status()).isEqualTo("REFERRED");
        assertThat(a.reviewId()).isNotNull().isNotEqualTo(b.reviewId());
        assertThat(a.version()).isOne();
        assertThat(service.get(a.id()).approvalResult()).isEqualTo("PENDING");
        assertThat(actions(a.id())).containsExactly("withdraw");
        error(409, () -> service.withdraw(a.id(), 0, a.reviewId()));
        error(409, () -> service.withdraw(a.id(), 1, b.reviewId()));
        as(field);
        assertThat(actions(a.id())).isEmpty();
        assertThat(service.get(a.id()).reviewId()).isNull();
        error(403, () -> service.withdraw(a.id(), 1, a.reviewId()));
        as(session);
        error(409, () -> service.complete(a.id(), 1, a.reviewId()));
        assertThat(device()).isEqualTo(before);
        as(reviewerSession);
        assertThat(reviews.visible())
                .extracting(EquipmentMasterReviews.EquipmentReviewView::id)
                .contains(a.reviewId(), b.reviewId());
        confirmReview(a.reviewId());
        assertThat(device()).isEqualTo(before);
        as(session);
        assertThat(service.get(a.id()).approvalResult()).isEqualTo("APPROVED");
        assertThat(actions(a.id())).containsExactly("complete");
        error(409, () -> service.withdraw(a.id(), 1, a.reviewId()));
        assertThat(actions(b.id())).containsExactly("withdraw");
        as(field);
        assertThat(actions(b.id())).isEmpty();
        as(session);
        error(409, () -> service.complete(b.id(), 1, a.reviewId()));
        error(409, () -> service.complete(b.id(), 1, b.reviewId()));
        error(409, () -> service.complete(a.id(), 0, a.reviewId()));
        var update =
                json.readValue(
                        "{\"version\":0,\"name\":\"核对后\",\"serialNo\":\"现场编号\"}",
                        com.plant.eam.asset.api.EquipmentUpdateRequest.class);
        error(409, () -> updates.update(equipment, update));
        grantUserPermission(verifier, "asset:equipment:edit");
        as(field);
        error(403, () -> service.complete(a.id(), 1, a.reviewId()));
        as(session);
        var done = service.complete(a.id(), 1, a.reviewId());
        assertThat(done.status()).isEqualTo("APPLIED");
        assertThat(done.appliedVersion()).isEqualTo(1);
        assertThat(device())
                .containsEntry("name", "核对后")
                .containsEntry("serial_no", "现场编号")
                .containsEntry("version", 1)
                .containsEntry("use_status", "RUNNING");
        error(409, () -> service.complete(a.id(), 1, a.reviewId()));
        assertThat(audits(equipment)).isOne();
        assertThat(audits(a.id())).isEqualTo(3);
        assertThat(
                        authzJdbc.queryForList(
                                "select review_id from asset.equipment_review_line where applied_at is not null and review_id in (?,?)",
                                UUID.class,
                                a.reviewId(),
                                b.reviewId()))
                .containsExactly(a.reviewId());
        assertThat(actions(b.id())).isEmpty();
    }

    @Test
    @DisplayName("AC-ASSET-010 仅原申请人能按原版撤回未办理的核对申请，保留原件且不能重办")
    void withdrawUnprocessedReview() throws Exception {
        prepareReview();
        var v = submit(mixed);
        var before = device();
        var linked = service.apply(v.id(), 0, "复核编号");
        assertThat(actions(v.id())).containsExactly("withdraw");
        var result = service.withdraw(v.id(), 1, linked.reviewId());
        assertThat(result.version()).isEqualTo(2);
        assertThat(result.reviewId()).isEqualTo(linked.reviewId());
        assertThat(result.approvalResult()).isEqualTo("WITHDRAWN");
        assertThat(actions(v.id())).isEmpty();
        error(409, () -> service.withdraw(v.id(), 2, linked.reviewId()));
        error(409, () -> service.complete(v.id(), 2, linked.reviewId()));
        assertThat(device()).isEqualTo(before);
        assertThat(audits(v.id())).isEqualTo(3);
    }

    @Test
    @DisplayName("型号必须匹配原厂家和分类，型号单独变化也需批准，原确认人失权时不办")
    void model() throws Exception {
        prepareReview();
        error(
                404,
                () ->
                        service.submit(
                                request(
                                        Result.MISMATCH,
                                        new Proposal(null, newModel, null, null, null))));
        UUID selected = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id) values(?,?,?,?)",
                selected,
                maker,
                selected.toString(),
                leaf);
        var v = submit(new Proposal(null, selected, null, null, null));
        var linked = service.apply(v.id(), 0, "复核型号");
        assertThat(linked.status()).isEqualTo("REFERRED");
        reviewerClassAccess();
        confirmReview(linked.reviewId());
        revoke(reviewer, "asset:equipment:confirm");
        assertThat(actions(v.id())).isEmpty();
        error(409, () -> service.complete(v.id(), 1, linked.reviewId()));
        assertThat(device()).containsEntry("model_id", model).containsEntry("version", 0);
    }

    @Test
    @DisplayName("设备组驳回保留审批结果和核对单，不能写入")
    void deniedApproval() throws Exception {
        prepareReview();
        var v = submit(mixed);
        var linked = service.apply(v.id(), 0, "核对铭牌");
        var task = pendingTaskId(reviewer);
        SecurityContextHolder.clearContext();
        mockMvc.perform(
                        post("/api/v1/approval/tasks/{id}/actions/reject", task)
                                .session(reviewerSession)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        approvalTaskVersion(task),
                                                        "opinion",
                                                        "退回核对"))))
                .andExpect(status().is2xxSuccessful());
        as(session);
        assertThat(service.get(v.id()).approvalResult()).isEqualTo("REJECTED");
        assertThat(actions(v.id())).isEmpty();
        error(409, () -> service.complete(v.id(), 1, linked.reviewId()));
        assertThat(device()).containsEntry("version", 0);
    }

    @Test
    @DisplayName("写后撤销复核权触发提交前回滚，档案、审核、审计均回到原状")
    void rollback() {
        var v = submit(name);
        var old = device();
        error(
                403,
                () ->
                        new TransactionTemplate(transactions)
                                .executeWithoutResult(
                                        tx -> {
                                            service.apply(v.id(), 0, null);
                                            assertThat(device()).containsEntry("version", 1);
                                            revoke(editor, "asset:verify:review");
                                        }));
        assertThat(device()).isEqualTo(old);
        assertThat(audits(v.id())).isOne();
        assertThat(audits(equipment)).isZero();
        assertThat(service.get(v.id()).status()).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("并发重交只有一单，两次复核只有一次写入")
    void concurrent() throws Exception {
        var input = request(Result.MISMATCH, name);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CyclicBarrier(2);
            Callable<UUID> submission =
                    () -> {
                        try {
                            as(field);
                            start.await(15, TimeUnit.SECONDS);
                            return service.submit(input).id();
                        } finally {
                            SecurityContextHolder.clearContext();
                        }
                    };
            var one = pool.submit(submission);
            var two = pool.submit(submission);
            var id = one.get(45, TimeUnit.SECONDS);
            assertThat(two.get(45, TimeUnit.SECONDS)).isEqualTo(id);
            Callable<Integer> check =
                    () -> {
                        try {
                            as(session);
                            start.await(15, TimeUnit.SECONDS);
                            service.apply(id, 0, null);
                            return 200;
                        } catch (BizException failure) {
                            return failure.status().value();
                        } finally {
                            SecurityContextHolder.clearContext();
                        }
                    };
            var a = pool.submit(check);
            var b = pool.submit(check);
            assertThat(List.of(a.get(45, TimeUnit.SECONDS), b.get(45, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
            assertThat(audits(id)).isEqualTo(2);
            assertThat(audits(equipment)).isOne();
        }
    }

    @Test
    @DisplayName("核对人碰巧是设备组当班人，不能查看需要自己批准的变更或批准原单")
    void noSelfApproval() throws Exception {
        prepareReview();
        grantUserPermission(reviewer, "asset:verify:submit");
        field = reviewerSession;
        var pending = submit(mixed);
        var linked = service.apply(pending.id(), 0, "送审");
        as(reviewerSession);
        assertThat(reviews.visible())
                .extracting(EquipmentMasterReviews.EquipmentReviewView::id)
                .doesNotContain(linked.reviewId());
        var task = pendingTaskId(reviewer);
        SecurityContextHolder.clearContext();
        mockMvc.perform(
                        post("/api/v1/approval/tasks/{id}/actions/approve", task)
                                .session(reviewerSession)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        approvalTaskVersion(task),
                                                        "opinion",
                                                        "自己审批"))))
                .andExpect(status().isNotFound());
        as(session);
        assertThat(service.get(pending.id()).approvalResult()).isEqualTo("PENDING");
        assertThat(pendingTaskId(reviewer)).isEqualTo(task);
        assertThat(device()).containsEntry("version", 0);
    }

    @Test
    @DisplayName("批准后原人办理事务失权，消费标记、变更历史、设备和核对单均回滚，原版仍能再办")
    void approvalRollback() throws Exception {
        prepareReview();
        var pending = submit(mixed);
        var linked = service.apply(pending.id(), 0, "核实");
        confirmReview(linked.reviewId());
        var before = device();
        var count =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_change_log where entity_id=?",
                        Integer.class,
                        equipment);
        error(
                403,
                () ->
                        new TransactionTemplate(transactions)
                                .executeWithoutResult(
                                        tx -> {
                                            var done =
                                                    service.complete(
                                                            pending.id(), 1, linked.reviewId());
                                            assertThat(done.status()).isEqualTo("APPLIED");
                                            revoke(editor, "asset:verify:review");
                                        }));
        assertThat(device()).isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_change_log where entity_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(count);
        assertThat(audits(pending.id())).isEqualTo(2);
        assertThat(audits(equipment)).isZero();
        assertThat(service.get(pending.id()).status()).isEqualTo("REFERRED");
        assertThat(actions(pending.id())).containsExactly("complete");
        assertThat(service.complete(pending.id(), 1, linked.reviewId()).status())
                .isEqualTo("APPLIED");
        assertThat(device()).containsEntry("version", 1);
    }

    @Test
    @DisplayName("原核对人仅能看自己的核对，原权限撤销后复核不能继续")
    void submitterLostAccess() {
        var v = submit(name);
        revoke(verifier, "asset:verify:review");
        as(field);
        assertThat(service.get(v.id()).id()).isEqualTo(v.id());
        error(403, () -> service.list());
        grantUserPermission(editor, "asset:verify:submit");
        as(session);
        var other = service.submit(request(Result.MATCH, null));
        as(field);
        error(404, () -> service.get(other.id()));
        revoke(verifier, "asset:equipment:view");
        error(404, () -> service.get(v.id()));
        as(session);
        assertThat(actions(v.id())).isEmpty();
        error(404, () -> service.apply(v.id(), 0, null));
        error(404, () -> service.reject(v.id(), 0, "复查"));
        assertThat(audits(v.id())).isOne();
    }

    void reviewerClassAccess() {
        grantUserPermission(reviewer, "asset:class:view");
        authzJdbc.update(
                """
            insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version)
            select uuidv7(),r.role_id,'READ',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL','ALL',0 from sys.iam_user u
            join sys.org_person_post p on u.person_id=p.person_id join sys.auth_post_role r on r.post_id=p.post_id where u.id=?
        """,
                reviewer);
    }

    @Test
    @DisplayName("历史拆下时刻还在未来，按扫码同一半开区间拒绝重叠在装")
    void overlappingPeriod() {
        var place = install();
        locationRead();
        var v = submit(name);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at,removed_at) values(?,?,?,?)",
                equipment,
                place,
                at.minusSeconds(300).atOffset(ZoneOffset.UTC),
                at.plusSeconds(3600).atOffset(ZoneOffset.UTC));
        assertThat(actions(v.id())).isEmpty();
        error(409, () -> service.reject(v.id(), 0, "需重新核实"));
        error(409, () -> service.apply(v.id(), 0, null));
        assertThat(audits(v.id())).isOne();
        assertThat(audits(equipment)).isZero();
    }

    @Test
    @DisplayName("原来未安装的设备装到不可见位置，历史核对单不能泄露新位置")
    void hiddenNewLocation() {
        var v = submit(name);
        install();
        error(404, () -> service.get(v.id()));
        assertThat(service.list()).extracting(View::id).doesNotContain(v.id());
        error(404, () -> service.apply(v.id(), 0, null));
        assertThat(audits(v.id())).isOne();
    }

    @Test
    @DisplayName("原型号单独变更须由原人按审批原件写回，设备组也不能借待办看到范围外型号")
    void modelApplied() throws Exception {
        prepareReview();
        UUID selected = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id) values(?,?,?,?)",
                selected,
                maker,
                selected.toString(),
                leaf);
        var v = submit(new Proposal(null, selected, null, null, null));
        var linked = service.apply(v.id(), 0, "型号");
        as(reviewerSession);
        assertThat(reviews.visible())
                .extracting(EquipmentMasterReviews.EquipmentReviewView::id)
                .doesNotContain(linked.reviewId());
        reviewerClassAccess();
        assertThat(reviews.visible())
                .extracting(EquipmentMasterReviews.EquipmentReviewView::id)
                .contains(linked.reviewId());
        confirmReview(linked.reviewId());
        as(session);
        assertThat(device()).containsEntry("model_id", model).containsEntry("version", 0);
        var done = service.complete(v.id(), 1, linked.reviewId());
        assertThat(done.original().modelId()).isEqualTo(model);
        assertThat(done.appliedVersion()).isOne();
        assertThat(device())
                .containsEntry("model_id", selected)
                .containsEntry("version", 1)
                .containsEntry("manufacturer_id", maker);
    }

    @Test
    @DisplayName("批准后设备版本漂移，不能消费或用原申请替代另一版")
    void staleAfterApproval() throws Exception {
        prepareReview();
        var pending = submit(mixed);
        var linked = service.apply(pending.id(), 0, "核对");
        confirmReview(linked.reviewId());
        authzJdbc.update("update asset.equipment set version=version+1 where id=?", equipment);
        assertThat(actions(pending.id())).isEmpty();
        error(409, () -> service.complete(pending.id(), 1, linked.reviewId()));
        assertThat(
                        authzJdbc.queryForObject(
                                "select applied_at is null from asset.equipment_review_line where review_id=?",
                                Boolean.class,
                                linked.reviewId()))
                .isTrue();
        assertThat(device())
                .containsEntry("version", 1)
                .containsEntry("name", "原设备")
                .containsEntry("serial_no", null);
    }
}
