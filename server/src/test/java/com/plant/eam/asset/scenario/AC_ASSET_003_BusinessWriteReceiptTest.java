package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.app.*;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.*;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-ASSET-003 Q-548真实事务来源幂等登记，来源为明确受控SPI")
class AC_ASSET_003_BusinessWriteReceiptTest extends AuthzScenarioSupport {
    @Autowired UserScopeApi scopes;
    @Autowired List<DocScopeApi> owners;
    @Autowired Ids ids;
    @Autowired Clock clock;
    @Autowired org.springframework.context.ApplicationEventPublisher publisher;
    @Autowired PlatformTransactionManager transactions;
    @Autowired com.plant.eam.audit.api.AuditApi audit;
    @Autowired com.plant.eam.asset.api.EquipmentBusinessWriteApi actualBusiness;
    EquipmentBusinessSourceProvider source;
    EquipmentBusinessWriteCoordinator coordinator;
    UUID actor, equipment, scopeRule, role;
    org.springframework.mock.web.MockHttpSession session;
    Request request;
    static final AtomicInteger sequence = new AtomicInteger(6000000);
    AtomicInteger calls = new AtomicInteger();

    void fixture() throws Exception {
        fixture(false);
    }

    void fixture(boolean scopeAdministration) throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        if (scopeAdministration)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                    role);
        actor = users.authorUserId();
        equipment = UUID.randomUUID();
        scopeRule = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','ALL','ALL',0)",
                scopeRule,
                authorRoleId(users));
        UUID classification = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'幂等测试分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,tech_status) values(?,?,'原设备',?,'S-A','D-A','RUNNING','GOOD')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification);
        session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        source = mock(EquipmentBusinessSourceProvider.class);
        when(source.docType()).thenReturn("TEST_SOURCE");
        when(source.verify(any()))
                .thenAnswer(
                        invocation ->
                                new Authorization(
                                        invocation.getArgument(0),
                                        actor,
                                        "测试来源操作者",
                                        "TEST-1",
                                        null));
        coordinator =
                new EquipmentBusinessWriteCoordinator(
                        authzJdbc,
                        new EquipmentBusinessSourceGuard(List.of(source), scopes, owners),
                        ids,
                        clock,
                        objectMapper);
        request =
                new Request(
                        "TEST_SOURCE",
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        equipment,
                        WriteKind.USE_STATUS,
                        objectMapper
                                .createObjectNode()
                                .put("status", "STANDBY")
                                .put("reason", "测试实际写回"));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    JsonNode write() {
        calls.incrementAndGet();
        authzJdbc.update(
                "update asset.equipment set use_status='STANDBY',version=version+1 where id=?",
                equipment);
        authzJdbc.update(
                "insert into asset.equipment_event(id,equipment_id,event_type,occurred_at,title) values(?,?,'USE_STATUS',?,'受控实际写回')",
                UUID.randomUUID(),
                equipment,
                java.time.OffsetDateTime.now(clock));
        return objectMapper.createObjectNode().put("version", 1);
    }

    EquipmentBusinessWriteCoordinator.Outcome execute(Request request) {
        return new TransactionTemplate(transactions)
                .execute(tx -> coordinator.execute(request, this::write));
    }

    long count(String table) {
        if ("receipt".equals(table))
            return authzJdbc.queryForObject(
                    "select count(*) from asset.business_write_receipt where equipment_id=?",
                    Long.class,
                    equipment);
        return authzJdbc.queryForObject(
                "select count(*) from asset.equipment_event where equipment_id=?",
                Long.class,
                equipment);
    }

    com.plant.eam.asset.api.EquipmentBusinessWriteApi business() {
        return new EquipmentBusinessEventService(
                coordinator,
                authzJdbc,
                audit,
                ids,
                clock,
                objectMapper,
                statuses(audit, publisher));
    }

    EquipmentBusinessStatusService statuses(
            com.plant.eam.audit.api.AuditApi auditing,
            org.springframework.context.ApplicationEventPublisher events) {
        return new EquipmentBusinessStatusService(
                coordinator, authzJdbc, auditing, ids, clock, objectMapper, events);
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-549新来源动作同状态只登记回执，重放及新实例均不改业务数据")
    void acknowledgesUnchangedBusinessStatuses() throws Exception {
        fixture();
        var events = mock(org.springframework.context.ApplicationEventPublisher.class);
        var service = statuses(audit, events);
        var before =
                authzJdbc.queryForObject(
                        "select to_jsonb(e)::text from asset.equipment e where id=?",
                        String.class,
                        equipment);
        for (var kind : List.of(WriteKind.USE_STATUS, WriteKind.TECH_STATUS)) {
            String status = kind == WriteKind.USE_STATUS ? "RUNNING" : "GOOD";
            var input =
                    new Request(
                            request.docType(),
                            request.docId(),
                            UUID.randomUUID(),
                            equipment,
                            kind,
                            objectMapper
                                    .createObjectNode()
                                    .put("status", status)
                                    .put("reason", "来源再次确认"));
            var first =
                    new TransactionTemplate(transactions)
                            .execute(
                                    tx ->
                                            kind == WriteKind.USE_STATUS
                                                    ? service.setUseStatus(input)
                                                    : service.setTechStatus(input));
            assertThat(first).isNotNull();
            assertThat(first.changed()).isFalse();
            assertThat(first.replayed()).isFalse();
            assertThat(first.version()).isZero();
            var replay =
                    new TransactionTemplate(transactions)
                            .execute(
                                    tx ->
                                            kind == WriteKind.USE_STATUS
                                                    ? service.setUseStatus(input)
                                                    : service.setTechStatus(input));
            assertThat(replay.changed()).isFalse();
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.status()).isEqualTo(status);
            var another =
                    new Request(
                            input.docType(),
                            input.docId(),
                            UUID.randomUUID(),
                            equipment,
                            kind,
                            input.payload());
            var second =
                    new TransactionTemplate(transactions)
                            .execute(
                                    tx ->
                                            kind == WriteKind.USE_STATUS
                                                    ? service.setUseStatus(another)
                                                    : service.setTechStatus(another));
            assertThat(second.changed()).isFalse();
            assertThat(second.replayed()).isFalse();
        }
        assertThat(
                        authzJdbc.queryForObject(
                                "select to_jsonb(e)::text from asset.equipment e where id=?",
                                String.class,
                                equipment))
                .isEqualTo(before);
        assertThat(count("receipt")).isEqualTo(4);
        assertThat(count("event")).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?",
                                Long.class,
                                equipment))
                .isZero();
        verifyNoInteractions(events);
    }

    Request statusRequest(WriteKind kind, String status) {
        return new Request(
                request.docType(),
                request.docId(),
                UUID.randomUUID(),
                equipment,
                kind,
                objectMapper.createObjectNode().put("status", status).put("reason", "来源真实动作确认"));
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-549两类正式状态真实变化写来源履历/审计/事件，重放返回原版本")
    void changesBusinessStatusesAndReplays() throws Exception {
        fixture();
        var events = mock(org.springframework.context.ApplicationEventPublisher.class);
        var service = statuses(audit, events);
        var use = statusRequest(WriteKind.USE_STATUS, "UNDER_REPAIR");
        var first = new TransactionTemplate(transactions).execute(tx -> service.setUseStatus(use));
        assertThat(first.changed()).isTrue();
        assertThat(first.replayed()).isFalse();
        assertThat(first.version()).isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select tech_status from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("GOOD");
        var tech = statusRequest(WriteKind.TECH_STATUS, "BAD");
        var second =
                new TransactionTemplate(transactions).execute(tx -> service.setTechStatus(tech));
        assertThat(second.changed()).isTrue();
        assertThat(second.version()).isEqualTo(2);
        var replay = new TransactionTemplate(transactions).execute(tx -> service.setUseStatus(use));
        assertThat(replay.version()).isEqualTo(1);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.changed()).isTrue();
        assertThat(count("receipt")).isEqualTo(2);
        assertThat(count("event")).isEqualTo(2);
        var persisted =
                authzJdbc.queryForList(
                        "select * from asset.equipment_event where equipment_id=? order by created_at,id",
                        equipment);
        for (var row : persisted) {
            assertThat(row.get("source_doc_id")).isEqualTo(request.docId());
            assertThat(row.get("source_doc_type")).isEqualTo("TEST_SOURCE");
            assertThat(row.get("source_doc_no")).isEqualTo("TEST-1");
            assertThat(row.get("operator_id")).isEqualTo(actor);
            assertThat(row.get("operator_name")).isEqualTo("测试来源操作者");
            assertThat(row.get("occurred_at")).isEqualTo(row.get("created_at"));
            var attrs = objectMapper.readTree(row.get("attrs").toString());
            assertThat(attrs.path("reason").asText()).isEqualTo("来源真实动作确认");
        }
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action in ('asset.equipment.business-use-status','asset.equipment.business-tech-status')",
                                Long.class,
                                equipment))
                .isEqualTo(2);
        var captured = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(events, times(2)).publishEvent(captured.capture());
        assertThat(captured.getAllValues())
                .anySatisfy(
                        value -> {
                            assertThat(value)
                                    .isInstanceOf(
                                            com.plant.eam.asset.api.EquipmentUseStatusChanged
                                                    .class);
                            var event = (com.plant.eam.asset.api.EquipmentUseStatusChanged) value;
                            assertThat(event.equipmentId()).isEqualTo(equipment);
                            assertThat(event.oldStatus()).isEqualTo("RUNNING");
                            assertThat(event.newStatus()).isEqualTo("UNDER_REPAIR");
                            assertThat(persisted)
                                    .anySatisfy(
                                            row ->
                                                    assertThat(
                                                                    ((java.sql.Timestamp)
                                                                                    row.get(
                                                                                            "occurred_at"))
                                                                            .toInstant())
                                                            .isEqualTo(
                                                                    event.changedAt().toInstant()));
                        });
        assertThat(captured.getAllValues())
                .anySatisfy(
                        value -> {
                            assertThat(value)
                                    .isInstanceOf(
                                            com.plant.eam.asset.api.EquipmentTechStatusChanged
                                                    .class);
                            var event = (com.plant.eam.asset.api.EquipmentTechStatusChanged) value;
                            assertThat(event.oldStatus()).isEqualTo("GOOD");
                            assertThat(event.newStatus()).isEqualTo("BAD");
                        });
        var parent =
                authzJdbc.queryForMap(
                        "select use_status,tech_status,version,updated_by from asset.equipment where id=?",
                        equipment);
        assertThat(parent)
                .containsEntry("use_status", "UNDER_REPAIR")
                .containsEntry("tech_status", "BAD")
                .containsEntry("version", 2)
                .containsEntry("updated_by", actor);
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-549同值也拒绝异载荷及已撤回来源，不产生额外业务写入")
    void rejectsUnchangedConflictAndRevokedSource() throws Exception {
        fixture();
        var service = statuses(audit, publisher);
        var input = statusRequest(WriteKind.USE_STATUS, "RUNNING");
        new TransactionTemplate(transactions).execute(tx -> service.setUseStatus(input));
        var different =
                new Request(
                        input.docType(),
                        input.docId(),
                        input.actionInstanceId(),
                        equipment,
                        input.kind(),
                        objectMapper
                                .createObjectNode()
                                .put("status", "RUNNING")
                                .put("reason", "冲突载荷"));
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(tx -> service.setUseStatus(different)))
                .isInstanceOf(BizException.class);
        when(source.verify(any())).thenReturn(null);
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(tx -> service.setUseStatus(input)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(
                                                tx ->
                                                        service.setUseStatus(
                                                                statusRequest(
                                                                        WriteKind.USE_STATUS,
                                                                        "RUNNING"))))
                .isInstanceOf(BizException.class);
        assertThat(count("receipt")).isEqualTo(1);
        assertThat(count("event")).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-549实际容器状态API无真实来源拥有方拒绝且零写入")
    void actualStatusApisRejectMissingSource() throws Exception {
        fixture();
        assertThatThrownBy(
                        () ->
                                actualBusiness.setUseStatus(
                                        statusRequest(WriteKind.USE_STATUS, "RUNNING")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                actualBusiness.setTechStatus(
                                        statusRequest(WriteKind.TECH_STATUS, "BAD")))
                .isInstanceOf(BizException.class);
        assertThat(count("receipt")).isZero();
        assertThat(count("event")).isZero();
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-549状态严格载荷/种类校验，禁止伪造身份或源字段")
    void rejectsInvalidBusinessStatusPayload() throws Exception {
        fixture();
        var service = statuses(audit, publisher);
        var input = statusRequest(WriteKind.USE_STATUS, "RUNNING");
        var invalid = new ArrayList<JsonNode>();
        for (String field :
                List.of("actorId", "sourceDocNo", "locationId", "version", "occurredAt"))
            invalid.add(
                    ((tools.jackson.databind.node.ObjectNode) input.payload()).put(field, "伪造"));
        invalid.add(
                ((tools.jackson.databind.node.ObjectNode) input.payload()).put("status", "GOOD"));
        invalid.add(((tools.jackson.databind.node.ObjectNode) input.payload()).put("reason", " "));
        invalid.add(
                ((tools.jackson.databind.node.ObjectNode) input.payload())
                        .put("reason", "a".repeat(301)));
        for (var payload : invalid) {
            var bad =
                    new Request(
                            input.docType(),
                            input.docId(),
                            input.actionInstanceId(),
                            equipment,
                            input.kind(),
                            payload);
            assertThatThrownBy(
                            () ->
                                    new TransactionTemplate(transactions)
                                            .execute(tx -> service.setUseStatus(bad)))
                    .isInstanceOf(BizException.class);
        }
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(tx -> service.setTechStatus(input)))
                .isInstanceOf(BizException.class);
        assertThat(count("receipt")).isZero();
        assertThat(count("event")).isZero();
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-549状态审计后受控篡改使状态/履历/真实审计/回执全回滚")
    void rollsBackBusinessStatusAfterAuditMutation() throws Exception {
        fixture();
        com.plant.eam.audit.api.AuditApi controlled =
                command -> {
                    var receipt = audit.log(command);
                    authzJdbc.update(
                            "update asset.equipment set name='审计后篡改' where id=?", equipment);
                    return receipt;
                };
        var service = statuses(controlled, publisher);
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(
                                                tx ->
                                                        service.setTechStatus(
                                                                statusRequest(
                                                                        WriteKind.TECH_STATUS,
                                                                        "BAD"))))
                .isInstanceOf(BizException.class);
        assertBusinessEventRolledBack();
        assertThat(
                        authzJdbc.queryForObject(
                                "select tech_status from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("GOOD");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?",
                                Long.class,
                                equipment))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-549同值返回后父晚变仍阻止提交，动作回执回滚")
    void rollsBackUnchangedStatusOnCommitMutation() throws Exception {
        fixture();
        var service = statuses(audit, publisher);
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(
                                                tx -> {
                                                    var saved =
                                                            service.setUseStatus(
                                                                    statusRequest(
                                                                            WriteKind.USE_STATUS,
                                                                            "RUNNING"));
                                                    assertThat(saved.changed()).isFalse();
                                                    authzJdbc.update(
                                                            "update asset.equipment set name='返回后篡改' where id=?",
                                                            equipment);
                                                    return null;
                                                }))
                .isInstanceOf(BizException.class);
        assertBusinessEventRolledBack();
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-549当前真实WRITE撤回后同值重放/新动作和真实变化一律404")
    void rejectsBusinessStatusAfterWriteScopeRevoked() throws Exception {
        fixture(true);
        var service = statuses(audit, publisher);
        var input = statusRequest(WriteKind.USE_STATUS, "RUNNING");
        new TransactionTemplate(transactions).execute(tx -> service.setUseStatus(input));
        var context = SecurityContextHolder.getContext();
        try {
            mockMvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                    .delete(
                                            "/api/v1/authz/roles/{id}/scope-rules/{ruleId}",
                                            role,
                                            scopeRule)
                                    .param("version", "0")
                                    .session(session)
                                    .with(
                                            org.springframework.security.test.web.servlet.request
                                                    .SecurityMockMvcRequestPostProcessors.csrf()))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isNoContent());
        } finally {
            SecurityContextHolder.setContext(context);
        }
        for (var denied :
                List.of(
                        input,
                        statusRequest(WriteKind.USE_STATUS, "RUNNING"),
                        statusRequest(WriteKind.USE_STATUS, "STANDBY"))) {
            assertThatThrownBy(
                            () ->
                                    new TransactionTemplate(transactions)
                                            .execute(tx -> service.setUseStatus(denied)))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            ex ->
                                    assertThat(ex.status())
                                            .isEqualTo(
                                                    org.springframework.http.HttpStatus.NOT_FOUND));
        }
        assertThat(count("receipt")).isEqualTo(1);
        assertThat(count("event")).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-549真实变化缺审计回执回滚且不发布领域事件")
    void rejectsBusinessStatusWithoutAuditReceipt() throws Exception {
        fixture();
        var events = mock(org.springframework.context.ApplicationEventPublisher.class);
        var service = statuses(command -> null, events);
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(
                                                tx ->
                                                        service.setUseStatus(
                                                                statusRequest(
                                                                        WriteKind.USE_STATUS,
                                                                        "STANDBY"))))
                .isInstanceOf(BizException.class);
        assertBusinessEventRolledBack();
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("RUNNING");
        verifyNoInteractions(events);
    }

    Request eventRequest() {
        var payload =
                objectMapper
                        .createObjectNode()
                        .put("eventType", "REPAIR")
                        .put(
                                "occurredAt",
                                java.time.OffsetDateTime.now(clock).minusDays(1).toString())
                        .put("title", "来源业务已核验的维修摘要")
                        .put("description", "真实来源摘要测试");
        payload.putObject("attrs").put("cause", "来源已核验原因").put("downtimeHours", 1.5);
        return new Request(
                request.docType(),
                request.docId(),
                request.actionInstanceId(),
                equipment,
                WriteKind.EVENT,
                payload);
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-550正式履历入口保存可信来源/摘要/审计，跨事务重放零重复写")
    void recordsBusinessEventAndReplays() throws Exception {
        fixture();
        var event = eventRequest();
        var service = business();
        var first = new TransactionTemplate(transactions).execute(tx -> service.recordEvent(event));
        assertThat(first).isNotNull();
        assertThat(first.replayed()).isFalse();
        var row =
                authzJdbc.queryForMap(
                        "select * from asset.equipment_event where id=?", first.eventId());
        assertThat(row.get("source_doc_type")).isEqualTo(event.docType());
        assertThat(row.get("source_doc_id")).isEqualTo(event.docId());
        assertThat(row.get("source_doc_no")).isEqualTo("TEST-1");
        assertThat(row.get("operator_id")).isEqualTo(actor);
        assertThat(row.get("operator_name")).isEqualTo("测试来源操作者");
        assertThat(row.get("event_type")).isEqualTo("REPAIR");
        assertThat(row.get("location_id")).isNull();
        assertThat(objectMapper.readTree(row.get("attrs").toString()))
                .isEqualTo(event.payload().get("attrs"));
        var again = new TransactionTemplate(transactions).execute(tx -> service.recordEvent(event));
        assertThat(again.replayed()).isTrue();
        assertThat(again.eventId()).isEqualTo(first.eventId());
        assertThat(again.version()).isEqualTo(first.version());
        assertThat(count("event")).isEqualTo(1);
        assertThat(count("receipt")).isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.record-business-event'",
                                Long.class,
                                equipment))
                .isEqualTo(1);
        var parent =
                authzJdbc.queryForMap(
                        "select version,use_status,tech_status from asset.equipment where id=?",
                        equipment);
        assertThat(parent.get("version")).isEqualTo(1);
        assertThat(parent.get("use_status")).isEqualTo("RUNNING");
        assertThat(parent.get("tech_status")).isEqualTo("GOOD");
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-550容器内正式API缺真实来源提供方失败关闭")
    void actualBusinessApiRejectsMissingSource() throws Exception {
        fixture();
        var event = eventRequest();
        assertThatThrownBy(() -> actualBusiness.recordEvent(event))
                .isInstanceOf(BizException.class);
        assertThat(count("event")).isZero();
        assertThat(count("receipt")).isZero();
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-550严格摘要白名单，拒绝伪造身份/位置、保留动作或非法结构")
    void rejectsInvalidBusinessEventPayload() throws Exception {
        fixture();
        var event = eventRequest();
        var service = business();
        var invalid = new ArrayList<tools.jackson.databind.node.ObjectNode>();
        for (String field : List.of("operatorId", "sourceDocNo", "locationId", "attrVersionId"))
            invalid.add(
                    ((tools.jackson.databind.node.ObjectNode) event.payload()).put(field, "伪造"));
        invalid.add(
                ((tools.jackson.databind.node.ObjectNode) event.payload())
                        .put("eventType", "INSTALL"));
        invalid.add(
                ((tools.jackson.databind.node.ObjectNode) event.payload())
                        .put("eventType", "CUSTOM"));
        invalid.add(
                ((tools.jackson.databind.node.ObjectNode) event.payload())
                        .put("occurredAt", "2026-10-01"));
        invalid.add(((tools.jackson.databind.node.ObjectNode) event.payload()).put("attrs", "非对象"));
        for (var payload : invalid) {
            var bad =
                    new Request(
                            event.docType(),
                            event.docId(),
                            event.actionInstanceId(),
                            equipment,
                            WriteKind.EVENT,
                            payload);
            assertThatThrownBy(
                            () ->
                                    new TransactionTemplate(transactions)
                                            .execute(tx -> service.recordEvent(bad)))
                    .isInstanceOf(BizException.class);
        }
        assertThat(count("event")).isZero();
        assertThat(count("receipt")).isZero();
    }

    UUID historyPosition() {
        UUID unit = UUID.randomUUID(), tag = UUID.randomUUID();
        String code = UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,effective_owner_org_id) values(?,?,1,'UNIT',?,'测试装置',?)",
                unit,
                "/" + unit + "/",
                "U-" + code,
                organizationId(actor));
        authzJdbc.update(
                "insert into asset.location(id,parent_id,path,depth,node_type,code,tag_no,name,effective_owner_org_id,unit_id) values(?,?,?,2,'TAG',?,?,'测试位号',?,?)",
                tag,
                unit,
                "/" + unit + "/" + tag + "/",
                "T-" + code,
                "T-" + code,
                organizationId(actor),
                unit);
        return tag;
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-550历史位置取事件时刻的安装区间，不取当前设备位置")
    void usesHistoricalInstallationPosition() throws Exception {
        fixture();
        var event = eventRequest();
        var service = business();
        var time = java.time.OffsetDateTime.parse(event.payload().path("occurredAt").asText());
        UUID historical = historyPosition(), current = historyPosition();
        authzJdbc.update(
                "insert into asset.install_hist(id,equipment_id,location_id,installed_at,removed_at) values(?,?,?,?,?)",
                UUID.randomUUID(),
                equipment,
                historical,
                time.minusDays(1),
                time.plusHours(1));
        authzJdbc.update(
                "insert into asset.install_hist(id,equipment_id,location_id,installed_at) values(?,?,?,?)",
                UUID.randomUUID(),
                equipment,
                current,
                time.plusHours(1));
        authzJdbc.update("update asset.equipment set location_id=? where id=?", current, equipment);
        var result =
                new TransactionTemplate(transactions).execute(tx -> service.recordEvent(event));
        assertThat(
                        authzJdbc.queryForObject(
                                "select location_id from asset.equipment_event where id=?",
                                UUID.class,
                                result.eventId()))
                .isEqualTo(historical);
        assertThat(
                        authzJdbc.queryForObject(
                                "select location_id from asset.equipment where id=?",
                                UUID.class,
                                equipment))
                .isEqualTo(current);
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-550安装历史重叠拒绝写回，零履历/审计/回执")
    void rejectsOverlappingInstallations() throws Exception {
        fixture();
        var event = eventRequest();
        var service = business();
        var time = java.time.OffsetDateTime.parse(event.payload().path("occurredAt").asText());
        UUID location = historyPosition();
        for (int i = 0; i < 2; i++)
            authzJdbc.update(
                    "insert into asset.install_hist(id,equipment_id,location_id,installed_at) values(?,?,?,?)",
                    UUID.randomUUID(),
                    equipment,
                    location,
                    time.minusDays(1));
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(tx -> service.recordEvent(event)))
                .isInstanceOf(BizException.class);
        assertBusinessEventRolledBack();
    }

    void assertBusinessEventRolledBack() {
        assertThat(count("event")).isZero();
        assertThat(count("receipt")).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.record-business-event'",
                                Long.class,
                                equipment))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-550真实审计后父篡改使履历/审计/幂等回执全回滚")
    void rejectsAuditTimeMutation() throws Exception {
        fixture();
        var event = eventRequest();
        com.plant.eam.audit.api.AuditApi controlled =
                command -> {
                    var receipt = audit.log(command);
                    authzJdbc.update(
                            "update asset.equipment set name='受控审计后改动' where id=?", equipment);
                    return receipt;
                };
        var service =
                new EquipmentBusinessEventService(
                        coordinator,
                        authzJdbc,
                        controlled,
                        ids,
                        clock,
                        objectMapper,
                        statuses(controlled, publisher));
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(tx -> service.recordEvent(event)))
                .isInstanceOf(BizException.class);
        assertBusinessEventRolledBack();
    }

    @Test
    @DisplayName("AC-ASSET-003 Q-550正式命令返回后履历晚变阻止提交")
    void rejectsBusinessEventCommitMutation() throws Exception {
        fixture();
        var event = eventRequest();
        var service = business();
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(
                                                tx -> {
                                                    var saved = service.recordEvent(event);
                                                    authzJdbc.update(
                                                            "update asset.equipment_event set title='受控返回后改动' where id=?",
                                                            saved.eventId());
                                                    return null;
                                                }))
                .isInstanceOf(BizException.class);
        assertBusinessEventRolledBack();
    }

    @Test
    @DisplayName("AC-ASSET-003 首次实际提交；同源同载荷跨事务重放原结果且零重复写")
    void commitsAndReplaysWithoutRepeatingWrite() throws Exception {
        fixture();
        var first = execute(request);
        assertThat(first).isNotNull();
        assertThat(first.replayed()).isFalse();
        assertThat(first.result().path("version").asInt()).isEqualTo(1);
        ((tools.jackson.databind.node.ObjectNode) first.result()).put("version", 999);
        var replay = execute(request);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.result().path("version").asInt()).isEqualTo(1);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(count("receipt")).isEqualTo(1);
        assertThat(count("event")).isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-003 同键不同载荷冲突且保留原登记及业务数据")
    void rejectsDifferentPayload() throws Exception {
        fixture();
        execute(request);
        var other =
                new Request(
                        request.docType(),
                        request.docId(),
                        request.actionInstanceId(),
                        equipment,
                        request.kind(),
                        objectMapper.createObjectNode().put("status", "IDLE"));
        assertThatThrownBy(() -> execute(other)).isInstanceOf(BizException.class);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(count("receipt")).isEqualTo(1);
        assertThat(count("event")).isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-003 来源晚变导致保存及幂等登记真实回滚")
    void rollsBackWhenSourceChanges() throws Exception {
        fixture();
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(
                                                tx ->
                                                        coordinator.execute(
                                                                request,
                                                                () -> {
                                                                    var result = write();
                                                                    when(source.verify(any()))
                                                                            .thenReturn(null);
                                                                    return result;
                                                                })))
                .isInstanceOf(BizException.class);
        assertThat(count("receipt")).isZero();
        assertThat(count("event")).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-003 方法返回后父或登记篡改提交拒绝且全部回滚")
    void rejectsLateParentAndReceiptChanges() throws Exception {
        fixture();
        for (String target : List.of("parent", "receipt")) {
            assertThatThrownBy(
                            () ->
                                    new TransactionTemplate(transactions)
                                            .execute(
                                                    tx -> {
                                                        coordinator.execute(request, this::write);
                                                        if ("parent".equals(target))
                                                            authzJdbc.update(
                                                                    "update asset.equipment set name='受控晚变' where id=?",
                                                                    equipment);
                                                        else
                                                            authzJdbc.update(
                                                                    "update asset.business_write_receipt set result='{}'::jsonb where equipment_id=?",
                                                                    equipment);
                                                        return null;
                                                    }))
                    .isInstanceOf(BizException.class);
            assertThat(count("receipt")).isZero();
            assertThat(count("event")).isZero();
        }
    }

    @Test
    @DisplayName("AC-ASSET-003 数据库唯一键拒绝同源动作重复登记")
    void databaseRejectsDuplicateActionReceipt() throws Exception {
        fixture();
        execute(request);
        assertThatThrownBy(
                        () ->
                                authzJdbc.update(
                                        """
            insert into asset.business_write_receipt(id,source_doc_type,source_doc_id,action_instance_id,equipment_id,write_kind,payload,result)
            select ?,source_doc_type,source_doc_id,action_instance_id,equipment_id,write_kind,payload,result
            from asset.business_write_receipt where equipment_id=?
            """,
                                        UUID.randomUUID(),
                                        equipment))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .satisfies(
                        failure -> {
                            var cause =
                                    ((org.springframework.dao.DataIntegrityViolationException)
                                                    failure)
                                            .getMostSpecificCause();
                            assertThat(cause).isInstanceOf(java.sql.SQLException.class);
                            assertThat(((java.sql.SQLException) cause).getSQLState())
                                    .isEqualTo("23505");
                        });
        assertThat(count("receipt")).isEqualTo(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"source", "receipt"})
    @DisplayName("AC-ASSET-003 重放返回后撤来源或篡改原登记仍拒绝提交且不重复业务写")
    void replaysAlsoProtectCommit(String target) throws Exception {
        fixture();
        execute(request);
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(
                                                tx -> {
                                                    var outcome =
                                                            coordinator.execute(
                                                                    request, this::write);
                                                    assertThat(outcome.replayed()).isTrue();
                                                    if ("source".equals(target))
                                                        when(source.verify(any())).thenReturn(null);
                                                    else
                                                        authzJdbc.update(
                                                                "update asset.business_write_receipt set result='{}'::jsonb where equipment_id=?",
                                                                equipment);
                                                    return null;
                                                }))
                .isInstanceOf(BizException.class);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(count("receipt")).isEqualTo(1);
        assertThat(count("event")).isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select result->>'version' from asset.business_write_receipt where equipment_id=?",
                                String.class,
                                equipment))
                .isEqualTo("1");
    }

    @Test
    @DisplayName("AC-ASSET-003 重放仍须当前来源授权；缺方从不调用保存")
    void replayRequiresCurrentSource() throws Exception {
        fixture();
        execute(request);
        when(source.verify(any())).thenReturn(null);
        assertThatThrownBy(() -> execute(request)).isInstanceOf(BizException.class);
        assertThat(calls.get()).isEqualTo(1);
        coordinator =
                new EquipmentBusinessWriteCoordinator(
                        authzJdbc,
                        new EquipmentBusinessSourceGuard(List.of(), scopes, owners),
                        ids,
                        clock,
                        objectMapper);
        assertThatThrownBy(() -> execute(request)).isInstanceOf(BizException.class);
        assertThat(calls.get()).isEqualTo(1);
    }
}
