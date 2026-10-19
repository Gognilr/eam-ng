package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.app.EquipmentAttributeMigrationProvider;
import com.plant.eam.attr.app.AttrMigrationService;
import com.plant.eam.attr.spi.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ATTR-006 设备与型号根参数完整迁移真实IAM/嵌入PG；非生产副本/实际并发")
class AC_ATTR_006_EquipmentModelMigrationTest extends AuthzScenarioSupport {
    @Autowired EquipmentAttributeMigrationProvider provider;
    @Autowired PlatformTransactionManager transactions;
    @Autowired AttrMigrationService migrations;

    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    static final AtomicInteger sequence = new AtomicInteger();
    UUID equipment, model, classId, from, to, template;
    MigrationPlan plan;

    DemoUsers fixture() throws Exception {
        var user = createDemoUsers();
        for (String permission :
                List.of(
                        "sys:attr:publish",
                        "sys:attr:view",
                        "asset:equipment:edit",
                        "asset:model:edit"))
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    authorRoleId(user),
                    permission);
        for (String type : List.of("EQUIPMENT", "ASSET_CLASS"))
            authzJdbc.update(
                    "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'WRITE',ARRAY[?]::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                    UUID.randomUUID(),
                    authorRoleId(user),
                    type);
        classId = UUID.randomUUID();
        equipment = UUID.randomUUID();
        model = UUID.randomUUID();
        UUID manufacturer = UUID.randomUUID();
        UUID root = UUID.randomUUID(), branch = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'迁移测试专业','D-A','S-A')",
                root,
                "/" + root + "/",
                root.toString());
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,2,?,'迁移测试大类','D-A','S-A')",
                branch,
                root,
                "/" + root + "/" + branch + "/",
                branch.toString());
        authzJdbc.update(
                "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,3,?,'迁移测试子类','D-A','S-A')",
                classId,
                branch,
                "/" + root + "/" + branch + "/" + classId + "/",
                classId.toString());
        authzJdbc.update(
                "insert into asset.manufacturer(id,name,enabled) values(?,?,false)",
                manufacturer,
                manufacturer.toString());
        template = UUID.randomUUID();
        from = UUID.randomUUID();
        to = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,current_version_id) values(?,?,'迁移模板','EQUIP_CLASS',?,?)",
                template,
                template.toString(),
                classId.toString(),
                to);
        for (UUID version : List.of(from, to)) {
            String code = version.equals(from) ? "power" : "ratedPower";
            authzJdbc.update(
                    "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,?,?,cast(? as jsonb))",
                    version,
                    template,
                    version.equals(from) ? 1 : 2,
                    version.equals(from) ? "RETIRED" : "PUBLISHED",
                    "{\"fields\":[{\"code\":\""
                            + code
                            + "\",\"name\":\"参数\",\"type\":\"NUMBER\"}]}");
        }
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,attrs,attr_version_id,remark) values(?,?,'迁移设备',?,'S-A','D-A','IDLE',cast(? as jsonb),?,'保留备注')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classId,
                "{\"power\":5.6,\"historic\":\"保留\"}",
                from);
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id,common_attrs,attr_version_id,enabled) values(?,?,?,?,cast(? as jsonb),?,false)",
                model,
                manufacturer,
                model.toString(),
                classId,
                "{\"power\":7.2,\"historic\":null}",
                from);
        plan =
                new MigrationPlan(
                        template,
                        from,
                        to,
                        "EQUIP_CLASS",
                        classId.toString(),
                        objectMapper.readTree(
                                "{\"operations\":[{\"type\":\"RENAME_FIELD\",\"from\":\"power\",\"to\":\"ratedPower\"}]}"));
        authzJdbc.update(
                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id) values(?,?,'HISTORIC',1,cast(? as jsonb),?)",
                UUID.randomUUID(),
                equipment,
                "{\"power\":10}",
                from);
        authzJdbc.update(
                "insert into asset.equipment_event(id,equipment_id,event_type,record_type_code,occurred_at,title,attrs,attr_version_id) values(?,?,'CUSTOM','HISTORIC','2026-10-01T00:00:00Z'::timestamptz,'原专属记录',cast(? as jsonb),?)",
                UUID.randomUUID(),
                equipment,
                "{\"power\":11}",
                from);
        authzJdbc.update(
                "insert into sys.attr_migration(id,created_by,template_id,from_version_id,to_version_id,mapping,status,affected_count) values(?,?,?,?,?,cast(? as jsonb),'RUNNING',2)",
                UUID.randomUUID(),
                user.authorUserId(),
                template,
                from,
                to,
                objectMapper.writeValueAsString(plan.mapping()));
        var session = login(user.authorUsername(), user.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        return user;
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void previewsAndMigratesBothOwnersWithoutChangingStatesOrOtherValues() throws Exception {
        var tx = new TransactionTemplate(transactions);
        var user =
                tx.execute(
                        status -> {
                            try {
                                return fixture();
                            } catch (Exception error) {
                                throw new IllegalStateException(error);
                            }
                        });
        var impact = tx.execute(status -> provider.preview(plan, user.authorUserId()));
        assertThat(impact).isNotNull();
        assertThat(impact.affectedCount()).isEqualTo(2);
        assertThat(impact.examples()).hasSize(1);
        tx.executeWithoutResult(status -> provider.migrate(plan, user.authorUserId()));
        assertThat(
                        authzJdbc.queryForObject(
                                "select attrs->>'ratedPower' from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("5.6");
        assertThat(
                        authzJdbc.queryForObject(
                                "select common_attrs->>'ratedPower' from asset.model where id=?",
                                String.class,
                                model))
                .isEqualTo("7.2");
        assertThat(
                        authzJdbc.queryForObject(
                                "select use_status from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("IDLE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.model where id=?", Boolean.class, model))
                .isFalse();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select attr_version_id from asset.model where id=?",
                                UUID.class,
                                model))
                .isEqualTo(to);
        assertThat(
                        authzJdbc.queryForObject(
                                "select attr_version_id from asset.equipment_sub_row where equipment_id=?",
                                UUID.class,
                                equipment))
                .isEqualTo(from);
        assertThat(
                        authzJdbc.queryForObject(
                                "select attrs->>'power' from asset.equipment_event where equipment_id=?",
                                String.class,
                                equipment))
                .isEqualTo("11");
        assertThat(
                        authzJdbc.queryForObject(
                                "select attr_version_id from asset.equipment_event where equipment_id=?",
                                UUID.class,
                                equipment))
                .isEqualTo(from);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.attribute.migrated' and (doc_id=? or doc_id=?)",
                                Long.class,
                                equipment,
                                model))
                .isEqualTo(2L);
    }

    void originals() {
        assertThat(
                        authzJdbc.queryForObject(
                                "select attrs->>'power' from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("5.6");
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.model where id=?", Integer.class, model))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select attr_version_id from asset.model where id=?",
                                UUID.class,
                                model))
                .isEqualTo(from);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EQUIPMENT", "ASSET_CLASS"})
    void anyMissingWriteScopeRejectsEntireBatch(String type) throws Exception {
        var user = fixture();
        authzJdbc.update(
                "update sys.auth_scope_rule set access='READ' where role_id=? and doc_types @> ARRAY[?]::varchar(40)[]",
                authorRoleId(user),
                type);
        assertThatThrownBy(() -> provider.preview(plan, user.authorUserId()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(404));
        assertThatThrownBy(() -> provider.migrate(plan, user.authorUserId()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(404));
        originals();
    }

    @ParameterizedTest
    @ValueSource(strings = {"asset:equipment:edit", "asset:model:edit"})
    void anyMissingOwnerPermissionRejectsEntireBatch(String permission) throws Exception {
        var user = fixture();
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code=?",
                authorRoleId(user),
                permission);
        assertThatThrownBy(() -> provider.preview(plan, user.authorUserId()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(403));
        assertThatThrownBy(() -> provider.migrate(plan, user.authorUserId()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(403));
        originals();
    }

    @Test
    void targetConflictAndStaleCountCannotPartiallyMigrate() throws Exception {
        var user = fixture();
        authzJdbc.update(
                "update asset.model set common_attrs=cast(? as jsonb) where id=?",
                "{\"power\":7.2,\"ratedPower\":9}",
                model);
        assertThatThrownBy(() -> provider.preview(plan, user.authorUserId()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> provider.migrate(plan, user.authorUserId()))
                .isInstanceOf(IllegalArgumentException.class);
        originals();
        authzJdbc.update(
                "update asset.model set common_attrs=cast(? as jsonb) where id=?",
                "{\"power\":7.2}",
                model);
        authzJdbc.update(
                "update sys.attr_migration set affected_count=3 where template_id=?", template);
        assertThatThrownBy(() -> provider.migrate(plan, user.authorUserId()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(409));
        originals();
    }

    @Test
    void backgroundExecutionNeedsActualRunningCreatorReceipt() throws Exception {
        var user = fixture();
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> provider.preview(plan, user.authorUserId()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(401));
        authzJdbc.update(
                "update sys.attr_migration set status='PREVIEWED' where template_id=?", template);
        assertThatThrownBy(() -> provider.migrate(plan, user.authorUserId()))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(403));
        originals();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROW", "PERMISSION"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void outerDoneAuditMutationStillRollsBackBothOwnersAndTask(String change) throws Exception {
        var tx = new TransactionTemplate(transactions);
        var user =
                tx.execute(
                        status -> {
                            try {
                                return fixture();
                            } catch (Exception error) {
                                throw new IllegalStateException(error);
                            }
                        });
        UUID job =
                authzJdbc.queryForObject(
                        "select id from sys.attr_migration where template_id=?",
                        UUID.class,
                        template);
        AuditApi target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(audit);
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            Object result = call.callRealMethod();
                            if ("ATTR_MIGRATION_DONE".equals(command.action())) {
                                if ("ROW".equals(change))
                                    authzJdbc.update(
                                            "update asset.model set remark='外层审计后错误值' where id=?",
                                            model);
                                else
                                    authzJdbc.update(
                                            "delete from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                                            authorRoleId(user));
                            }
                            return result;
                        })
                .when(target)
                .log(org.mockito.ArgumentMatchers.any());
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> migrations.perform(job)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error ->
                                assertThat(error.status().value())
                                        .isEqualTo("ROW".equals(change) ? 409 : 403));
        originals();
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.attr_migration where id=?",
                                String.class,
                                job))
                .isEqualTo("RUNNING");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.attribute.migrated' and (doc_id=? or doc_id=?)",
                                Long.class,
                                equipment,
                                model))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='ATTR_MIGRATION_DONE'",
                                Long.class,
                                job))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select remark from asset.model where id=?", String.class, model))
                .isNull();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_role_permission where role_id=? and permission_code='asset:model:edit'",
                                Long.class,
                                authorRoleId(user)))
                .isEqualTo(1L);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void actualHttpWorkerUsesStoredCreatorAndCompletesBothOwners() throws Exception {
        var tx = new TransactionTemplate(transactions);
        var user =
                tx.execute(
                        status -> {
                            try {
                                return fixture();
                            } catch (Exception error) {
                                throw new IllegalStateException(error);
                            }
                        });
        // 本方法走真实HTTP新建任务；旧RUNNING仅为直接SPI夹具，保留并标失败避免双同计划回执。
        authzJdbc.update(
                "update sys.attr_migration set status='FAILED' where template_id=?", template);
        var session = login(user.authorUsername(), user.authorPassword());
        var created =
                mockMvc.perform(
                                post("/api/v1/attr/migrations")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "templateId",
                                                                template,
                                                                "fromVersionId",
                                                                from,
                                                                "toVersionId",
                                                                to,
                                                                "mapping",
                                                                plan.mapping()))))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.affectedCount").value(2))
                        .andReturn();
        UUID job =
                UUID.fromString(
                        objectMapper
                                .readTree(created.getResponse().getContentAsString())
                                .path("id")
                                .asString());
        var noPrincipal = new AtomicBoolean();
        AuditApi target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(audit);
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            if ("asset.attribute.migrated".equals(command.action())) {
                                assertThat(command.operatorId()).isEqualTo(user.authorUserId());
                                noPrincipal.set(
                                        SecurityContextHolder.getContext().getAuthentication()
                                                == null);
                            }
                            return call.callRealMethod();
                        })
                .when(target)
                .log(org.mockito.ArgumentMatchers.any());
        mockMvc.perform(
                        post("/api/v1/attr/migrations/{id}/actions/run", job)
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isAccepted());
        tools.jackson.databind.JsonNode result = null;
        for (int attempt = 0; attempt < 50; attempt++) {
            var response =
                    mockMvc.perform(get("/api/v1/attr/migrations/{id}", job).session(session))
                            .andExpect(status().isOk())
                            .andReturn();
            result = objectMapper.readTree(response.getResponse().getContentAsString());
            if (Set.of("DONE", "FAILED").contains(result.path("status").asString())) break;
            Thread.sleep(100);
        }
        assertThat(result.path("status").asString()).isEqualTo("DONE");
        assertThat(result.path("doneCount").intValue()).isEqualTo(2);
        assertThat(result.path("examples")).isEmpty();
        assertThat(noPrincipal.get()).isTrue();
        assertThat(
                        authzJdbc.queryForObject(
                                "select attr_version_id from asset.equipment where id=?",
                                UUID.class,
                                equipment))
                .isEqualTo(to);
        assertThat(
                        authzJdbc.queryForObject(
                                "select common_attrs->>'ratedPower' from asset.model where id=?",
                                String.class,
                                model))
                .isEqualTo("7.2");
        assertThat(
                        authzJdbc.queryForObject(
                                "select attr_version_id from asset.equipment_event where equipment_id=?",
                                UUID.class,
                                equipment))
                .isEqualTo(from);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='ATTR_MIGRATION_DONE'",
                                Long.class,
                                job))
                .isEqualTo(1L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FROM", "TO"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void fullPublishedDefinitionChangeAfterDoneAuditCannotCommit(String which) throws Exception {
        var tx = new TransactionTemplate(transactions);
        var user =
                tx.execute(
                        status -> {
                            try {
                                return fixture();
                            } catch (Exception error) {
                                throw new IllegalStateException(error);
                            }
                        });
        UUID job =
                authzJdbc.queryForObject(
                        "select id from sys.attr_migration where template_id=?",
                        UUID.class,
                        template);
        UUID version = "FROM".equals(which) ? from : to;
        String definition =
                authzJdbc.queryForObject(
                        "select definition::text from sys.attr_template_version where id=?",
                        String.class,
                        version);
        AuditApi target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(audit);
        doAnswer(
                        call -> {
                            AuditCommand command = call.getArgument(0);
                            Object result = call.callRealMethod();
                            if ("ATTR_MIGRATION_DONE".equals(command.action()))
                                authzJdbc.update(
                                        "update sys.attr_template_version set definition=jsonb_set(definition,'{fields,0,name}',to_jsonb(cast(? as text))) where id=?",
                                        "外层审计后错误名称",
                                        version);
                            return result;
                        })
                .when(target)
                .log(org.mockito.ArgumentMatchers.any());
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> migrations.perform(job)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        error -> assertThat(error.status().value()).isEqualTo(409));
        originals();
        assertThat(
                        authzJdbc.queryForObject(
                                "select definition::text from sys.attr_template_version where id=?",
                                String.class,
                                version))
                .isEqualTo(definition);
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.attr_migration where id=?",
                                String.class,
                                job))
                .isEqualTo("RUNNING");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.attribute.migrated' and (doc_id=? or doc_id=?)",
                                Long.class,
                                equipment,
                                model))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='ATTR_MIGRATION_DONE'",
                                Long.class,
                                job))
                .isZero();
    }
}
