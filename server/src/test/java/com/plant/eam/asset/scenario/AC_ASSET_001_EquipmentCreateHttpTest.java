package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.asset.api.EquipmentCreateRequest;
import com.plant.eam.asset.api.EquipmentUpdateRequest;
import com.plant.eam.asset.app.EquipmentCreationService;
import com.plant.eam.asset.app.EquipmentUpdateService;
import com.plant.eam.asset.support.EquipmentReviewSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.DomainEvent;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.*;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
@Import(AC_ASSET_001_EquipmentCreateHttpTest.EventConfiguration.class)
@DisplayName("AC-ASSET-001 Q-537首次建账，真实IAM/HTTP/嵌入PG")
class AC_ASSET_001_EquipmentCreateHttpTest extends EquipmentReviewSupport {
    @Autowired EquipmentCreationService creations;
    @Autowired PlatformTransactionManager transactions;
    @Autowired EquipmentUpdateService updates;
    @Autowired com.plant.eam.asset.app.EquipmentStatusChangeService statusChanges;
    @Autowired CommittedEvents committedEvents;
    @Autowired RetryingCreatedListener retryingCreatedListener;
    @Autowired org.springframework.modulith.events.FailedEventPublications failedPublications;
    UUID role, actor, organization, leaf, maker, model, template, version;
    String domain, specialty;
    MockHttpSession session;

    @BeforeEach
    void resetCommittedEvents() {
        committedEvents.values().clear();
        retryingCreatedListener.configure(null);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class EventConfiguration {
        @Bean
        CommittedEvents committedEvents() {
            return new CommittedEvents();
        }

        @Bean
        RetryingCreatedListener retryingCreatedListener() {
            return new RetryingCreatedListener();
        }
    }

    static class RetryingCreatedListener {
        private volatile UUID targetClass;
        private final List<Integer> outcomes = new java.util.concurrent.CopyOnWriteArrayList<>();

        public List<Integer> outcomes() {
            return List.copyOf(outcomes);
        }

        private final java.util.concurrent.atomic.AtomicInteger attempts =
                new java.util.concurrent.atomic.AtomicInteger();
        private final List<com.plant.eam.asset.api.EquipmentCreated> delivered =
                new java.util.concurrent.CopyOnWriteArrayList<>();

        public void configure(UUID targetClass) {
            this.targetClass = targetClass;
            attempts.set(0);
            outcomes.clear();
            delivered.clear();
        }

        public int attempts() {
            return attempts.get();
        }

        public List<com.plant.eam.asset.api.EquipmentCreated> delivered() {
            return List.copyOf(delivered);
        }

        @org.springframework.modulith.events.ApplicationModuleListener(
                id = "q545-test-retrying-created")
        public void created(com.plant.eam.asset.api.EquipmentCreated event) {
            if (!event.classId().equals(targetClass)) return;
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            outcomes.add(status);
                        }
                    });
            if (attempts.incrementAndGet() == 1) throw new IllegalStateException("Q-545测试专用首次接收失败");
            delivered.add(event);
        }
    }

    @Test
    @DisplayName("AC-ASSET-001 Q-545真实事件登记保留失败并通过框架重投同一登记完成")
    void persistsAndResubmitsFailedCreationPublication() throws Exception {
        fixture();
        retryingCreatedListener.configure(leaf);
        var response = approvedCreation(body()).andExpect(status().isCreated()).andReturn();
        UUID id =
                UUID.fromString(
                        objectMapper
                                .readTree(response.getResponse().getContentAsString())
                                .path("equipmentId")
                                .asText());
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(
                        () -> {
                            assertThat(retryingCreatedListener.attempts()).isEqualTo(1);
                            assertThat(retryingCreatedListener.outcomes())
                                    .containsExactly(TransactionSynchronization.STATUS_ROLLED_BACK);
                            assertThat(publication(id).get("status")).isEqualTo("FAILED");
                        });
        var failed = publication(id);
        UUID publicationId = (UUID) failed.get("id");
        String payload = failed.get("serialized_event").toString();
        assertThat(failed.get("completion_date")).isNull();
        assertThat(retryingCreatedListener.delivered()).isEmpty();
        var event = objectMapper.readValue(payload, com.plant.eam.asset.api.EquipmentCreated.class);
        assertThat(event.equipmentId()).isEqualTo(id);
        assertThat(event.classId()).isEqualTo(leaf);
        failedPublications.resubmit(
                org.springframework.modulith.events.ResubmissionOptions.defaults()
                        .withMinAge(java.time.Duration.ZERO)
                        .withFilter(
                                publication -> publication.getIdentifier().equals(publicationId)));
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(10))
                .untilAsserted(
                        () -> {
                            assertThat(retryingCreatedListener.attempts()).isEqualTo(2);
                            assertThat(retryingCreatedListener.outcomes())
                                    .containsExactly(
                                            TransactionSynchronization.STATUS_ROLLED_BACK,
                                            TransactionSynchronization.STATUS_COMMITTED);
                            assertThat(retryingCreatedListener.delivered()).containsExactly(event);
                            assertThat(publication(id).get("status")).isEqualTo("COMPLETED");
                        });
        var completed = publication(id);
        assertThat(completed.get("id")).isEqualTo(publicationId);
        assertThat(completed.get("serialized_event")).isEqualTo(payload);
        assertThat(completed.get("completion_date")).isNotNull();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment where id=?", Long.class, id))
                .isEqualTo(1L);
    }

    Map<String, Object> publication(UUID equipmentId) {
        return authzJdbc.queryForMap(
                "select id,status,completion_date,serialized_event from sys.event_publication where listener_id=? and event_type=? and cast(serialized_event as jsonb)->>'equipmentId'=?",
                "q545-test-retrying-created",
                com.plant.eam.asset.api.EquipmentCreated.class.getName(),
                equipmentId.toString());
    }

    static class CommittedEvents {
        final List<DomainEvent> events = new java.util.concurrent.CopyOnWriteArrayList<>();

        public List<DomainEvent> values() {
            return events;
        }

        @TransactionalEventListener
        public void afterCommit(DomainEvent event) {
            events.add(event);
        }
    }

    List<DomainEvent> events(String type) {
        return committedEvents.values().stream()
                .filter(
                        event -> {
                            try {
                                return type.equals(event.getClass().getField("TYPE").get(null));
                            } catch (ReflectiveOperationException failure) {
                                throw new AssertionError(failure);
                            }
                        })
                .toList();
    }

    void withIdentity(Runnable work) {
        var original = SecurityContextHolder.getContext();
        SecurityContextHolder.setContext(
                (org.springframework.security.core.context.SecurityContext)
                        session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            work.run();
        } finally {
            SecurityContextHolder.setContext(original);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("AC-ASSET-001 Q-545建账及可选初始安装仅在真实提交后发布事件")
    void publishesCreationEventsOnlyAfterCommit(boolean installed) throws Exception {
        fixture();
        UUID location = installed ? position("TAG") : null;
        var input = body();
        if (installed) {
            input.remove("custodianOrgId");
            input.put("locationId", location.toString());
        }
        confirmReview(submitMaster(session, null, input.toString()));
        var request = objectMapper.treeToValue(input, EquipmentCreateRequest.class);
        var id = new AtomicReference<UUID>();
        withIdentity(
                () ->
                        new TransactionTemplate(transactions)
                                .executeWithoutResult(
                                        tx -> {
                                            id.set(creations.create(request).equipmentId());
                                            assertThat(committedEvents.values()).isEmpty();
                                        }));
        assertThat(events("asset.equipment.created")).hasSize(1);
        var created = objectMapper.valueToTree(events("asset.equipment.created").getFirst());
        assertThat(created.path("equipmentId").asText()).isEqualTo(id.get().toString());
        assertThat(created.path("classId").asText()).isEqualTo(leaf.toString());
        var createdAt =
                authzJdbc.queryForObject(
                        "select created_at from asset.equipment where id=?",
                        (rs, n) -> rs.getObject(1, java.time.OffsetDateTime.class),
                        id.get());
        assertThat(java.time.OffsetDateTime.parse(created.path("createdAt").asText()).toInstant())
                .isEqualTo(createdAt.toInstant());
        assertThat(events("asset.equipment.installed")).hasSize(installed ? 1 : 0);
        assertThat(committedEvents.values()).hasSize(installed ? 2 : 1);
        if (installed) {
            var event = objectMapper.valueToTree(events("asset.equipment.installed").getFirst());
            assertThat(event.path("equipmentId").asText()).isEqualTo(id.get().toString());
            assertThat(event.path("locationId").asText()).isEqualTo(location.toString());
            assertThat(event.path("installedAt").asText())
                    .isEqualTo(created.path("createdAt").asText());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("AC-ASSET-001 Q-545主动回滚或提交前父篡改不投递建账及安装事件")
    void doesNotDeliverCreationEventsAfterRollback(boolean corrupt) throws Exception {
        fixture();
        var input = body();
        input.remove("custodianOrgId");
        input.put("locationId", position("TAG").toString());
        confirmReview(submitMaster(session, null, input.toString()));
        var request = objectMapper.treeToValue(input, EquipmentCreateRequest.class);
        var id = new AtomicReference<UUID>();
        Runnable command =
                () ->
                        withIdentity(
                                () ->
                                        new TransactionTemplate(transactions)
                                                .executeWithoutResult(
                                                        tx -> {
                                                            id.set(
                                                                    creations
                                                                            .create(request)
                                                                            .equipmentId());
                                                            assertThat(committedEvents.values())
                                                                    .isEmpty();
                                                            if (corrupt)
                                                                authzJdbc.update(
                                                                        "update asset.equipment set name='受控提交前改动' where id=?",
                                                                        id.get());
                                                            else tx.setRollbackOnly();
                                                        }));
        if (corrupt) assertThatThrownBy(command::run).isInstanceOf(BizException.class);
        else command.run();
        assertThat(id.get()).isNotNull();
        assertThat(committedEvents.values()).isEmpty();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.event_publication where event_type=? and serialized_event::jsonb->>'equipmentId'=?",
                                Long.class,
                                com.plant.eam.asset.api.EquipmentCreated.class.getName(),
                                id.get().toString()))
                .isZero();
        for (String sql :
                List.of(
                        "select count(*) from asset.equipment where id=?",
                        "select count(*) from asset.install_hist where equipment_id=?",
                        "select count(*) from asset.equipment_event where equipment_id=?",
                        "select count(*) from sys.aud_log where doc_id=?"))
            assertThat(authzJdbc.queryForObject(sql, Long.class, id.get())).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"use", "tech"})
    @DisplayName("AC-ASSET-001 Q-545手工状态真实提交的事件含原新状态，同值拒绝不新增")
    void publishesCommittedStatusChanges(String kind) throws Exception {
        fixture(false, true);
        save(body()).andExpect(status().isConflict());
        assertThat(count()).isZero();
        var result = approvedCreation(body()).andExpect(status().isCreated()).andReturn();
        UUID id =
                UUID.fromString(
                        objectMapper
                                .readTree(result.getResponse().getContentAsString())
                                .path("equipmentId")
                                .asText());
        committedEvents.values().clear();
        String target = "use".equals(kind) ? "RUNNING" : "GOOD";
        String content = "{\"version\":0,\"status\":\"" + target + "\",\"reason\":\"事件验收\"}";
        mockMvc.perform(
                        post("/api/v1/asset/equipments/{id}/actions/set-" + kind + "-status", id)
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(content))
                .andExpect(status().isOk());
        String type = "asset.equipment." + kind + "-status-changed";
        assertThat(events(type)).hasSize(1);
        assertThat(committedEvents.values()).hasSize(1);
        var event = objectMapper.valueToTree(events(type).getFirst());
        assertThat(event.path("equipmentId").asText()).isEqualTo(id.toString());
        assertThat(event.path("oldStatus").asText())
                .isEqualTo("use".equals(kind) ? "STANDBY" : "DEFECTIVE");
        assertThat(event.path("newStatus").asText()).isEqualTo(target);
        var at =
                authzJdbc.queryForObject(
                        "select updated_at from asset.equipment where id=?",
                        (rs, n) -> rs.getObject(1, java.time.OffsetDateTime.class),
                        id);
        assertThat(java.time.OffsetDateTime.parse(event.path("changedAt").asText()).toInstant())
                .isEqualTo(at.toInstant());
        mockMvc.perform(
                        post("/api/v1/asset/equipments/{id}/actions/set-" + kind + "-status", id)
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(content.replace("\"version\":0", "\"version\":1")))
                .andExpect(status().isConflict());
        assertThat(committedEvents.values()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"use", "tech"})
    @DisplayName("AC-ASSET-001 Q-545状态命令返回后履历变更使提交回滚且不投递状态事件")
    void doesNotDeliverStatusEventsAfterFailedCommit(String kind) throws Exception {
        fixture(false, true);
        var response = approvedCreation(body()).andExpect(status().isCreated()).andReturn();
        UUID id =
                UUID.fromString(
                        objectMapper
                                .readTree(response.getResponse().getContentAsString())
                                .path("equipmentId")
                                .asText());
        committedEvents.values().clear();
        var request =
                new com.plant.eam.asset.api.EquipmentStatusChangeRequest(
                        0, "use".equals(kind) ? "RUNNING" : "GOOD", "事件回滚验收");
        assertThatThrownBy(
                        () ->
                                withIdentity(
                                        () ->
                                                new TransactionTemplate(transactions)
                                                        .executeWithoutResult(
                                                                tx -> {
                                                                    if ("use".equals(kind))
                                                                        statusChanges.setUseStatus(
                                                                                id, request);
                                                                    else
                                                                        statusChanges.setTechStatus(
                                                                                id, request);
                                                                    assertThat(
                                                                                    committedEvents
                                                                                            .values())
                                                                            .isEmpty();
                                                                    authzJdbc.update(
                                                                            "update asset.equipment_event set title='受控提交前改动' where equipment_id=?",
                                                                            id);
                                                                })))
                .isInstanceOf(BizException.class);
        assertThat(committedEvents.values()).isEmpty();
        var row =
                authzJdbc.queryForMap(
                        "select version,use_status,tech_status from asset.equipment where id=?",
                        id);
        assertThat(row.get("version")).isEqualTo(0);
        assertThat(row.get("use_status")).isEqualTo("STANDBY");
        assertThat(row.get("tech_status")).isEqualTo("DEFECTIVE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                Long.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action=?",
                                Long.class,
                                id,
                                "asset.equipment.set-" + kind + "-status"))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-001 Q-545真实换子类提交后发布，文字修改不发布，晚变回滚不投递")
    void publishesOnlyCommittedClassChanges() throws Exception {
        fixture();
        var response = approvedCreation(body()).andExpect(status().isCreated()).andReturn();
        UUID id =
                UUID.fromString(
                        objectMapper
                                .readTree(response.getResponse().getContentAsString())
                                .path("equipmentId")
                                .asText());
        UUID nextClass = UUID.randomUUID(),
                nextModel = UUID.randomUUID(),
                nextTemplate = UUID.randomUUID(),
                nextVersion = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) select ?,parent_id,replace(path,cast(id as text),cast(? as text)),level,?,'事件目标分类',domain_code,specialty_code from asset.equip_class where id=?",
                nextClass,
                nextClass,
                nextClass.toString(),
                leaf);
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id) values(?,?,?,?)",
                nextModel,
                maker,
                nextModel.toString(),
                nextClass);
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref) values(?,?,'事件目标模板','EQUIP_CLASS',?)",
                nextTemplate,
                nextTemplate.toString(),
                nextClass.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) select ?,?,1,'PUBLISHED',definition from sys.attr_template_version where id=?",
                nextVersion,
                nextTemplate,
                version);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?",
                nextVersion,
                nextTemplate);
        var input = objectMapper.createObjectNode();
        input.put("version", 0);
        input.put("classId", nextClass.toString());
        input.put("modelId", nextModel.toString());
        input.put("attrVersionId", nextVersion.toString());
        input.set("attrs", body().get("attrs"));
        confirmReview(submitMaster(session, id, input.toString()));
        var request = objectMapper.treeToValue(input, EquipmentUpdateRequest.class);
        committedEvents.values().clear();
        assertThatThrownBy(
                        () ->
                                withIdentity(
                                        () ->
                                                new TransactionTemplate(transactions)
                                                        .executeWithoutResult(
                                                                tx -> {
                                                                    updates.update(id, request);
                                                                    assertThat(
                                                                                    committedEvents
                                                                                            .values())
                                                                            .isEmpty();
                                                                    authzJdbc.update(
                                                                            "update asset.equipment set name='受控提交前改动' where id=?",
                                                                            id);
                                                                })))
                .isInstanceOf(BizException.class);
        assertThat(committedEvents.values()).isEmpty();
        withIdentity(
                () ->
                        new TransactionTemplate(transactions)
                                .executeWithoutResult(
                                        tx -> {
                                            updates.update(id, request);
                                            assertThat(committedEvents.values()).isEmpty();
                                        }));
        assertThat(events("asset.equipment.class-changed")).hasSize(1);
        var event = objectMapper.valueToTree(events("asset.equipment.class-changed").getFirst());
        assertThat(event.path("equipmentId").asText()).isEqualTo(id.toString());
        assertThat(event.path("oldClassId").asText()).isEqualTo(leaf.toString());
        assertThat(event.path("newClassId").asText()).isEqualTo(nextClass.toString());
        var changedAt =
                authzJdbc.queryForObject(
                        "select updated_at from asset.equipment where id=?",
                        (rs, n) -> rs.getObject(1, java.time.OffsetDateTime.class),
                        id);
        assertThat(java.time.OffsetDateTime.parse(event.path("changedAt").asText()).toInstant())
                .isEqualTo(changedAt.toInstant());
        var text = objectMapper.createObjectNode().put("version", 1).put("name", "普通文字修改");
        var textRequest = objectMapper.treeToValue(text, EquipmentUpdateRequest.class);
        withIdentity(() -> updates.update(id, textRequest));
        assertThat(committedEvents.values()).hasSize(1);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void fixture() throws Exception {
        fixture(false);
    }

    void fixture(boolean administration) throws Exception {
        fixture(administration, false);
    }

    void fixture(boolean administration, boolean statusPermission) throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        actor = users.authorUserId();
        organization = organizationId(actor);
        domain = "D" + UUID.randomUUID().toString().substring(0, 8);
        specialty = "S" + UUID.randomUUID().toString().substring(0, 8);
        for (String permission :
                List.of("asset:equipment:edit", "sys:org:view", "asset:location:view"))
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        if (statusPermission)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:status')",
                    role);
        if (administration)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                    role);
        for (String type : List.of("EQUIPMENT", "ASSET_CLASS", "ORG_UNIT", "ASSET_LOCATION"))
            authzJdbc.update(
                    "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,cast(? as varchar(40)[]),'ALL','SPECIFIED',cast(? as varchar(32)[]),'SPECIFIED',cast(? as varchar(32)[]),0)",
                    UUID.randomUUID(),
                    role,
                    "EQUIPMENT".equals(type) ? "WRITE" : "READ",
                    "{" + type + "}",
                    "{" + specialty + "}",
                    "{" + domain + "}");
        authzJdbc.update("insert into asset.asset_domain(code,name) values(?,'POST域')", domain);
        authzJdbc.update(
                "insert into sys.cfg_dict_item(type_code,code,name) values('SPECIALTY',?,'POST专业')",
                specialty);
        UUID root = UUID.randomUUID(), middle = UUID.randomUUID();
        leaf = UUID.randomUUID();
        UUID parent = null;
        String path = "/";
        int level = 0;
        for (UUID id : List.of(root, middle, leaf)) {
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'POST分类',?,?)",
                    id,
                    parent,
                    path,
                    ++level,
                    id.toString(),
                    domain,
                    specialty);
            parent = id;
        }
        maker = UUID.randomUUID();
        model = UUID.randomUUID();
        template = UUID.randomUUID();
        version = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.manufacturer(id,name) values(?,?)", maker, maker.toString());
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id,common_attrs) values(?,?,?,?,'{\"mustNotMerge\":99}'::jsonb)",
                model,
                maker,
                model.toString(),
                leaf);
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref) values(?,?,'POST模板','EQUIP_CLASS',?)",
                template,
                template.toString(),
                leaf.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'PUBLISHED',cast(? as jsonb))",
                version,
                template,
                "{\"fields\":[{\"code\":\"label\",\"name\":\"说明\",\"type\":\"TEXT\",\"required\":true},{\"code\":\"linked\",\"name\":\"设备引用\",\"type\":\"REF_EQUIPMENT\"},{\"code\":\"files\",\"name\":\"文件\",\"type\":\"FILE\"}],\"subtables\":[],\"recordTypes\":[]}");
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, template);
        session = login(users.authorUsername(), users.authorPassword());
        try (var input =
                getClass().getResourceAsStream("/db/seed/default/config/number-rules.json")) {
            assertThat(input).isNotNull();
            for (var rule : objectMapper.readTree(input))
                if ("ASSET_EQUIP_CODE".equals(rule.path("code").asText()))
                    authzJdbc.update(
                            "insert into sys.cfg_number_rule(code,name,segments,enabled) values(?,?,cast(? as jsonb),true) on conflict(code) do nothing",
                            rule.get("code").asText(),
                            rule.get("name").asText(),
                            rule.path("content").get("segments").toString());
        }
    }

    ObjectNode body() {
        var n = objectMapper.createObjectNode();
        n.put("name", "初始设备");
        n.put("classId", leaf.toString());
        n.put("manufacturerId", maker.toString());
        n.put("modelId", model.toString());
        n.put("custodianOrgId", organization.toString());
        n.put("useStatus", "STANDBY");
        n.put("techStatus", "DEFECTIVE");
        n.put("specialEquipment", false);
        n.put("attrVersionId", version.toString());
        n.putObject("attrs").put("label", "最终完整参数");
        return n;
    }

    @Test
    @DisplayName("AC-ASSET-001 单笔建账预览、批准、原人按号办理，重放不重建")
    void singleApplication() throws Exception {
        fixture();
        grantUserPermission(actor, "asset:equipment:view");

        prepareReview();
        var content = objectMapper.createObjectNode().put("reason", "首次建账");
        content.set("create", body());
        String root = "/api/v1/asset/equipment-applications";
        for (var action : List.of("preview", "submit")) {
            var response =
                    mockMvc.perform(
                                    post(root + "/actions/" + action)
                                            .session(session)
                                            .with(csrf())
                                            .contentType(MediaType.APPLICATION_JSON)
                                            .content(content.toString()))
                            .andExpect(status().isOk())
                            .andReturn();
            assertThat(count()).isZero();
            if (action.equals("submit")) {
                UUID id =
                        objectMapper.readValue(
                                response.getResponse().getContentAsString(), UUID.class);
                confirmReview(id);
                var path = root + "/" + id + "/actions/apply";
                var result =
                        mockMvc.perform(post(path).session(session).with(csrf()))
                                .andExpect(status().isOk())
                                .andReturn();
                assertThat(
                                objectMapper
                                        .readTree(result.getResponse().getContentAsString())
                                        .path("equipmentId")
                                        .asText())
                        .isNotBlank();
                mockMvc.perform(post(path).session(session).with(csrf()))
                        .andExpect(status().isConflict());
                assertThat(count()).isOne();
            }
        }
    }

    ResultActions approvedCreation(ObjectNode input) throws Exception {
        confirmReview(submitMaster(session, null, input.toString()));
        return save(input);
    }

    ResultActions save(ObjectNode input) throws Exception {
        return mockMvc.perform(
                post("/api/v1/asset/equipments")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(input.toString()));
    }

    @Test
    @DisplayName("AC-ASSET-001 仅edit首次建账真实提交，未安装属地与显式状态、当前完整参数及审计")
    void createsUninstalledWithCustodianAndExplicitStates() throws Exception {
        fixture();
        save(body()).andExpect(status().isConflict());
        assertThat(count()).isZero();
        var result = approvedCreation(body()).andExpect(status().isCreated()).andReturn();
        var response = objectMapper.readTree(result.getResponse().getContentAsString());
        UUID id = UUID.fromString(response.path("equipmentId").asText());
        assertThat(response.path("version").asInt(-1)).isZero();
        assertThat(response.path("equipCode").asText()).matches("EQ[0-9]{7}");
        var row = authzJdbc.queryForMap("select * from asset.equipment where id=?", id);
        var indexed =
                authzJdbc.queryForMap(
                        "select title,snippet,visibility,owner_org_id from sys.srch_doc where doc_type='EQUIPMENT' and doc_id=? and enabled",
                        id);
        assertThat(indexed.get("title")).isEqualTo(row.get("name"));
        assertThat(indexed.get("snippet")).isEqualTo(row.get("equip_code") + " " + row.get("name"));
        assertThat(indexed.get("visibility")).isEqualTo("SCOPED");
        assertThat(indexed.get("owner_org_id")).isEqualTo(organization);
        assertThat(row.get("owner_org_id")).isEqualTo(organization);
        assertThat(row.get("location_id")).isNull();
        assertThat(row.get("tag_no")).isNull();
        assertThat(row.get("unit_id")).isNull();
        assertThat(row.get("use_status")).isEqualTo("STANDBY");
        assertThat(row.get("tech_status")).isEqualTo("DEFECTIVE");
        assertThat(row.get("created_by")).isEqualTo(actor);
        assertThat(row.get("attr_version_id")).isEqualTo(version);
        assertThat(objectMapper.readTree(row.get("attrs").toString()))
                .isEqualTo(body().get("attrs"));
        assertThat(row.get("usage_blocked")).isEqualTo(false);
        assertThat(row.get("running")).isEqualTo(false);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.install_hist where equipment_id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and category='BUSINESS'",
                                Integer.class,
                                id))
                .isEqualTo(1);
    }

    UUID position(String kind) {
        UUID unit = UUID.randomUUID(), id = UUID.randomUUID();
        String suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,effective_owner_org_id) values(?,?,1,'UNIT',?,'POST装置',?)",
                unit,
                "/" + unit + "/",
                "UNIT-" + suffix,
                organization);
        UUID parent = unit;
        String parentPath = "/" + unit + "/";
        int depth = 2;
        if ("SUB_TAG".equals(kind)) {
            parent = UUID.randomUUID();
            authzJdbc.update(
                    "insert into asset.location(id,parent_id,path,depth,node_type,code,tag_no,name,effective_owner_org_id,unit_id) values(?,?,?,2,'TAG',?,?,'POST主位号',?,?)",
                    parent,
                    unit,
                    parentPath + parent + "/",
                    "MAIN-" + suffix,
                    "M-" + suffix,
                    organization,
                    unit);
            parentPath += parent + "/";
            depth = 3;
        }
        authzJdbc.update(
                "insert into asset.location(id,parent_id,path,depth,node_type,code,tag_no,name,effective_owner_org_id,unit_id) values(?,?,?,?,?,?,?,'POST位号',?,?)",
                id,
                parent,
                parentPath + id + "/",
                depth,
                kind,
                "LOC-" + suffix,
                "P-" + suffix,
                organization,
                unit);
        return id;
    }

    @ParameterizedTest
    @ValueSource(strings = {"TAG", "SUB_TAG"})
    @DisplayName("AC-ASSET-001 初始位号安装真实提交，派生属地/装置/快照并生成同时间安装历史与INSTALL")
    void installsAtFreeReadablePosition(String kind) throws Exception {
        fixture();
        UUID location = position(kind);
        var input = body();
        input.remove("custodianOrgId");
        input.put("locationId", location.toString());
        var response = approvedCreation(input).andExpect(status().isCreated()).andReturn();
        UUID id =
                UUID.fromString(
                        objectMapper
                                .readTree(response.getResponse().getContentAsString())
                                .get("equipmentId")
                                .asText());
        var row = authzJdbc.queryForMap("select * from asset.equipment where id=?", id);
        var target = authzJdbc.queryForMap("select * from asset.location where id=?", location);
        assertThat(row.get("owner_org_id")).isEqualTo(organization);
        assertThat(row.get("location_id")).isEqualTo(location);
        assertThat(row.get("tag_no")).isEqualTo(target.get("tag_no"));
        assertThat(row.get("unit_id")).isEqualTo(target.get("unit_id"));
        var history =
                authzJdbc.queryForMap("select * from asset.install_hist where equipment_id=?", id);
        var event =
                authzJdbc.queryForMap(
                        "select * from asset.equipment_event where equipment_id=?", id);
        assertThat(history.get("location_id")).isEqualTo(location);
        assertThat(history.get("removed_at")).isNull();
        assertThat(history.get("installed_at"))
                .isEqualTo(event.get("occurred_at"))
                .isEqualTo(row.get("created_at"));
        assertThat(event.get("event_type")).isEqualTo("INSTALL");
        assertThat(event.get("operator_id")).isEqualTo(actor);
        assertThat(event.get("source_doc_id")).isNull();
        save(input).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment where location_id=?",
                                Integer.class,
                                location))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-001 非法/伪造JSON、缺显式状态或归属组合拒绝且不写设备")
    void rejectsMalformedAndMissingInitialization() throws Exception {
        fixture();
        long before = count();
        for (String field :
                List.of("useStatus", "techStatus", "specialEquipment", "attrs", "attrVersionId")) {
            var input = body();
            input.remove(field);
            save(input).andExpect(status().isBadRequest());
        }
        for (String field :
                List.of(
                        "version",
                        "equipCode",
                        "ownerOrgId",
                        "criticality",
                        "running",
                        "unknown")) {
            var input = body();
            input.put(field, "伪造");
            save(input).andExpect(status().isBadRequest());
        }
        for (String state : List.of("SEALED", "PENDING_SCRAP", "SCRAPPED", "UNKNOWN")) {
            var input = body();
            input.put("useStatus", state);
            save(input).andExpect(status().isBadRequest());
        }
        var invalid = body();
        invalid.put("dynamicSealCount", 1.2);
        save(invalid).andExpect(status().isBadRequest());
        invalid = body();
        invalid.put("specialEquipment", "false");
        save(invalid).andExpect(status().isBadRequest());
        invalid = body();
        invalid.remove("custodianOrgId");
        save(invalid).andExpect(status().isBadRequest());
        invalid = body();
        invalid.put("locationId", UUID.randomUUID().toString());
        save(invalid).andExpect(status().isBadRequest());
        assertThat(count()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EQUIPMENT", "ASSET_CLASS", "ORG_UNIT"})
    @DisplayName("AC-ASSET-001 拟设备WRITE/分类READ/保管组织READ缺失404且无新父记录")
    void rejectsMissingRealScope(String type) throws Exception {
        fixture();
        long before = count();
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and ?=any(doc_types)", role, type);
        save(body()).andExpect(status().isNotFound());
        assertThat(count()).isEqualTo(before);
    }

    @Test
    @DisplayName("AC-ASSET-001 缺edit403；主数据停用、当前模板失配及必填参数拒绝")
    void rejectsInactiveReferencesAndInvalidValues() throws Exception {
        fixture();
        long before = count();
        var input = body();
        input.withObject("attrs").remove("label");
        save(input).andExpect(status().isUnprocessableEntity());
        input = body();
        input.put("attrVersionId", UUID.randomUUID().toString());
        save(input).andExpect(status().isConflict());
        input = body();
        input.put("manufacturerId", UUID.randomUUID().toString());
        save(input).andExpect(status().isNotFound());
        authzJdbc.update("update asset.model set enabled=false where id=?", model);
        save(body()).andExpect(status().isConflict());
        authzJdbc.update("update asset.model set enabled=true where id=?", model);
        authzJdbc.update("update asset.equip_class set enabled=false where id=?", leaf);
        save(body()).andExpect(status().isConflict());
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:equipment:edit'",
                role);
        save(body()).andExpect(status().isForbidden());
        assertThat(count()).isEqualTo(before);
    }

    @Test
    @DisplayName("AC-ASSET-001 停用/不可读/非位号不能安装")
    void rejectsUnavailablePositions() throws Exception {
        fixture(true);
        UUID location = position("TAG");
        long before = count();
        var input = body();
        input.remove("custodianOrgId");
        input.put("locationId", location.toString());
        authzJdbc.update("update asset.location set status='DISABLED' where id=?", location);
        save(input).andExpect(status().isConflict());
        authzJdbc.update(
                "update asset.location set status='ACTIVE',node_type='AREA' where id=?", location);
        save(input).andExpect(status().isConflict());
        authzJdbc.update("update asset.location set node_type='TAG' where id=?", location);
        revoke("ASSET_LOCATION");
        save(input).andExpect(status().isNotFound());
        assertThat(count()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PARENT", "INSTALL", "TEMPLATE", "SCOPE", "FILE"})
    @DisplayName("AC-ASSET-001 保存返回后受控晚变，提交拒绝并回滚新父/安装/INSTALL/审计")
    void rollsBackLateChanges(String kind) throws Exception {
        fixture("SCOPE".equals(kind));
        UUID location = position("TAG");
        var input = body();
        input.remove("custodianOrgId");
        input.put("locationId", location.toString());
        UUID file = "FILE".equals(kind) ? tempFile() : null;
        if (file != null) input.withObject("attrs").putArray("files").add(file.toString());
        confirmReview(submitMaster(session, null, input.toString()));
        var request = objectMapper.treeToValue(input, EquipmentCreateRequest.class);
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        var created = new AtomicReference<UUID>();
        long before = count();
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                tx -> {
                                                    var result = creations.create(request);
                                                    created.set(result.equipmentId());
                                                    if ("PARENT".equals(kind))
                                                        authzJdbc.update(
                                                                "update asset.equipment set remark='晚变' where id=?",
                                                                result.equipmentId());
                                                    if ("INSTALL".equals(kind)
                                                            || "FILE".equals(kind))
                                                        authzJdbc.update(
                                                                "update asset.install_hist set removed_at=installed_at where equipment_id=?",
                                                                result.equipmentId());
                                                    if ("TEMPLATE".equals(kind))
                                                        authzJdbc.update(
                                                                "update sys.attr_template_version set definition=jsonb_set(definition,'{fields,0,name}','\"晚变\"'::jsonb) where id=?",
                                                                version);
                                                    if ("SCOPE".equals(kind)) revoke("EQUIPMENT");
                                                }))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isIn(404, 409));
        assertThat(created.get()).isNotNull();
        if (file != null) {
            assertThat(
                            authzJdbc.queryForObject(
                                    "select status from sys.file_object where id=?",
                                    String.class,
                                    file))
                    .isEqualTo("TEMP");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select count(*) from sys.file_ref where file_id=?",
                                    Integer.class,
                                    file))
                    .isZero();
        }
        assertThat(count()).isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.install_hist where equipment_id=?",
                                Integer.class,
                                created.get()))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                Integer.class,
                                created.get()))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and category='BUSINESS'",
                                Integer.class,
                                created.get()))
                .isZero();
    }

    void revoke(String type) {
        UUID rule =
                authzJdbc.queryForObject(
                        "select id from sys.auth_scope_rule where role_id=? and ?=any(doc_types)",
                        UUID.class,
                        role,
                        type);
        var context = SecurityContextHolder.getContext();
        try {
            mockMvc.perform(
                            delete("/api/v1/authz/roles/{id}/scope-rules/{ruleId}", role, rule)
                                    .param("version", "0")
                                    .session(session)
                                    .with(csrf()))
                    .andExpect(status().isNoContent());
        } catch (Exception error) {
            throw new AssertionError("真实范围撤销入口失败", error);
        } finally {
            SecurityContextHolder.setContext(context);
        }
    }

    UUID tempFile() {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view') on conflict do nothing",
                role);
        UUID blob = UUID.randomUUID(), file = UUID.randomUUID();
        String volume = "Q544" + UUID.randomUUID().toString().substring(0, 8);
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
        return file;
    }

    @Test
    @DisplayName("AC-ASSET-001 新建本人TEMP同事务绑定设备，其他新设备不能借ACTIVE；重复出厂编号409")
    void bindsOnlyOwnNewEquipmentFilesAndRejectsSerialConflict() throws Exception {
        fixture();
        UUID file = tempFile();
        var input = body();
        input.withObject("attrs").putArray("files").add(file.toString());
        input.put("serialNo", "唯一出厂编号");
        var response = approvedCreation(input).andExpect(status().isCreated()).andReturn();
        UUID id =
                UUID.fromString(
                        objectMapper
                                .readTree(response.getResponse().getContentAsString())
                                .get("equipmentId")
                                .asText());
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("ACTIVE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and doc_type='EQUIPMENT' and doc_id=? and not removed",
                                Integer.class,
                                file,
                                id))
                .isEqualTo(1);
        var duplicate = body();
        duplicate.put("serialNo", "唯一出厂编号");
        save(duplicate).andExpect(status().isConflict());
        input.remove("serialNo");
        save(input).andExpect(status().isNotFound());
        assertThat(count()).isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-001 首次参数无历史豁免，新设备引用核目标范围/四状态后保存")
    void newReferencesNeverBorrowHistoricalRetention() throws Exception {
        fixture();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                role);
        UUID target = UUID.randomUUID();
        String code =
                "EQ"
                        + String.format(
                                Locale.ROOT,
                                "%07d",
                                9700000 + new java.security.SecureRandom().nextInt(200000));
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'引用目标',?,?,'OTHER','IDLE')",
                target,
                code,
                leaf,
                specialty);
        var input = body();
        input.withObject("attrs").put("linked", target.toString());
        save(input).andExpect(status().isNotFound());
        authzJdbc.update("update asset.equipment set domain_code=? where id=?", domain, target);
        save(input).andExpect(status().isConflict());
        authzJdbc.update("update asset.equipment set use_status='RUNNING' where id=?", target);
        approvedCreation(input).andExpect(status().isCreated());
        assertThat(count()).isEqualTo(2);
    }

    @Test
    @DisplayName("AC-ASSET-001 Q-543子类策略仅供预填，显式特种值保存且初始关键性空、真实位号不改")
    void creationPoliciesDoNotOverwriteExplicitValuesOrInventAssessment() throws Exception {
        fixture();
        String defaultKind = "D" + UUID.randomUUID().toString().substring(0, 8);
        String selectedKind = "S" + UUID.randomUUID().toString().substring(0, 8);
        authzJdbc.update(
                "insert into sys.cfg_dict_type(code,name,module_code,hierarchical) values('SE_CATALOG','特种设备目录','asset',true) on conflict(code) do nothing");
        for (String code : List.of(defaultKind, selectedKind))
            authzJdbc.update(
                    "insert into sys.cfg_dict_item(type_code,code,name,enabled) values('SE_CATALOG',?,'初始策略测试种类',true)",
                    code);
        authzJdbc.update(
                "update asset.equip_class set force_criticality='A',default_se_kind=?,tag_prefix='ZZ' where id=?",
                defaultKind,
                leaf);
        var first = approvedCreation(body()).andExpect(status().isCreated()).andReturn();
        UUID firstId =
                UUID.fromString(
                        objectMapper
                                .readTree(first.getResponse().getContentAsString())
                                .get("equipmentId")
                                .asText());
        var original =
                authzJdbc.queryForMap(
                        "select criticality,criticality_at,special_equipment,se_kind_code,tag_no from asset.equipment where id=?",
                        firstId);
        assertThat(original.get("criticality")).isNull();
        assertThat(original.get("criticality_at")).isNull();
        assertThat(original.get("special_equipment")).isEqualTo(false);
        assertThat(original.get("se_kind_code")).isNull();
        assertThat(original.get("tag_no")).isNull();
        UUID location = position("TAG");
        var input = body();
        input.remove("custodianOrgId");
        input.put("locationId", location.toString());
        input.put("specialEquipment", true);
        input.put("seKindCode", selectedKind);
        var second = approvedCreation(input).andExpect(status().isCreated()).andReturn();
        UUID secondId =
                UUID.fromString(
                        objectMapper
                                .readTree(second.getResponse().getContentAsString())
                                .get("equipmentId")
                                .asText());
        var installed =
                authzJdbc.queryForMap(
                        "select criticality,criticality_at,special_equipment,se_kind_code,tag_no from asset.equipment where id=?",
                        secondId);
        assertThat(installed.get("criticality")).isNull();
        assertThat(installed.get("criticality_at")).isNull();
        assertThat(installed.get("special_equipment")).isEqualTo(true);
        assertThat(installed.get("se_kind_code")).isEqualTo(selectedKind).isNotEqualTo(defaultKind);
        assertThat(installed.get("tag_no"))
                .isEqualTo(
                        authzJdbc.queryForObject(
                                "select tag_no from asset.location where id=?",
                                String.class,
                                location));
        assertThat(installed.get("tag_no").toString()).doesNotStartWith("ZZ");
        assertThat(
                        authzJdbc.queryForMap(
                                "select criticality,criticality_at,special_equipment,se_kind_code,tag_no from asset.equipment where id=?",
                                firstId))
                .isEqualTo(original);
    }

    long count() {
        return authzJdbc.queryForObject(
                "select count(*) from asset.equipment where class_id=?", Long.class, leaf);
    }
}
