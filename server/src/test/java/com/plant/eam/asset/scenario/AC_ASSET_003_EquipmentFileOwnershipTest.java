package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 Q-518设备/履历文件元数据实际绑定；非上传字节/保存业务验收")
class AC_ASSET_003_EquipmentFileOwnershipTest extends AuthzScenarioSupport {
    @Autowired FileBusinessReferenceApi files;
    @Autowired List<BusinessFileOwnerProvider> owners;
    @Autowired PlatformTransactionManager transactions;
    UUID equipment, event, actor, role, file;
    static final java.util.concurrent.atomic.AtomicInteger sequence =
            new java.util.concurrent.atomic.AtomicInteger(7000000);

    void fixture(String access) throws Exception {
        var user = createDemoUsers();
        role = authorRoleId(user);
        for (String permission :
                List.of("asset:equipment:view", "asset:equipment:edit", "asset:equipment:record"))
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                access);
        UUID classification = UUID.randomUUID();
        equipment = UUID.randomUUID();
        event = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'文件测试分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,tech_status) values(?,?,'历史设备文件',?,'S-A','D-A','SCRAPPED','BAD')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification);
        authzJdbc.update(
                "insert into asset.equipment_event(id,equipment_id,event_type,occurred_at,title) values(?,?,'CUSTOM','2026-10-01T00:00:00Z','专属履历')",
                event,
                equipment);
        var session = login(user.authorUsername(), user.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        actor =
                ((UserPrincipal)
                                SecurityContextHolder.getContext()
                                        .getAuthentication()
                                        .getPrincipal())
                        .userId();
        String volume = "Q531" + UUID.randomUUID().toString().substring(0, 8);
        UUID blob = UUID.randomUUID();
        file = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.file_volume(code,name,root_path,kind) values(?,'仅元数据夹具','E:/unused-metadata-fixture','LOCAL')",
                volume);
        authzJdbc.update(
                "insert into sys.file_blob(id,sha256,size_bytes,mime_type,volume_code,rel_path) values(?,?,1,'application/pdf',?,'no-bytes-read.pdf')",
                blob,
                (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""),
                volume);
        authzJdbc.update(
                "insert into sys.file_object(id,blob_id,category,original_name,uploader_id,status) values(?,?,'DOCUMENT','元数据夹具.pdf',?,'TEMP')",
                file,
                blob,
                actor);
    }

    UUID target(String type) {
        return "EQUIPMENT".equals(type) ? equipment : event;
    }

    BusinessFileOwnerProvider owner(String type) {
        return owners.stream().filter(p -> type.equals(p.docType())).findFirst().orElseThrow();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"EQUIPMENT", "EQUIPMENT_EVENT"})
    @DisplayName("AC-ASSET-003 本人TEMP绑定并激活，原对象ACTIVE可复用且不重复引用")
    void ownTemporaryFileBindsAndExistingReferenceIsRetained(String type) throws Exception {
        fixture("WRITE");
        assertThat(files.bind(file, type, target(type))).isEqualTo(file);
        assertThat(files.requireAttachable(file, type, target(type))).isEqualTo(file);
        assertThat(files.bind(file, type, target(type))).isEqualTo(file);
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("ACTIVE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and doc_type=? and doc_id=? and not removed",
                                Long.class,
                                file,
                                type,
                                target(type)))
                .isEqualTo(1L);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"EQUIPMENT", "EQUIPMENT_EVENT"})
    void readGrantCannotAttach(String type) throws Exception {
        fixture("READ");
        assertThatThrownBy(() -> files.bind(file, type, target(type)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("TEMP");
    }

    @ParameterizedTest
    @ValueSource(strings = {"EQUIPMENT", "EQUIPMENT_EVENT"})
    void anotherBusinessPermissionCannotReplaceTheRequiredWriter(String type) throws Exception {
        fixture("WRITE");
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code=?",
                role,
                "EQUIPMENT".equals(type) ? "asset:equipment:edit" : "asset:equipment:record");
        assertThatThrownBy(() -> files.bind(file, type, target(type)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(403));
    }

    @ParameterizedTest
    @ValueSource(strings = {"EQUIPMENT", "EQUIPMENT_EVENT"})
    void otherUploaderAndOtherOwnerCannotBeRebound(String type) throws Exception {
        fixture("WRITE");
        authzJdbc.update(
                "update sys.file_object set uploader_id=? where id=?", UUID.randomUUID(), file);
        assertThatThrownBy(() -> files.requireAttachable(file, type, target(type)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        authzJdbc.update("update sys.file_object set uploader_id=? where id=?", actor, file);
        files.bind(file, type, target(type));
        String other = "EQUIPMENT".equals(type) ? "EQUIPMENT_EVENT" : "EQUIPMENT";
        assertThatThrownBy(() -> files.bind(file, other, target(other)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=?",
                                Long.class,
                                file))
                .isEqualTo(1L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"VOIDED", "REPAIR"})
    void invalidEventCannotReceiveNewFiles(String kind) throws Exception {
        fixture("WRITE");
        if ("VOIDED".equals(kind))
            authzJdbc.update("update asset.equipment_event set voided=true where id=?", event);
        else
            authzJdbc.update(
                    "update asset.equipment_event set event_type='REPAIR' where id=?", event);
        assertThatThrownBy(() -> files.bind(file, "EQUIPMENT_EVENT", event))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
    }

    @ParameterizedTest
    @ValueSource(strings = {"EQUIPMENT", "EQUIPMENT_EVENT"})
    void readProbePreservesHistoryButRejectsScopeAndMissingIdentity(String type) throws Exception {
        fixture("WRITE");
        authzJdbc.update("update asset.equipment_event set voided=true where id=?", event);
        assertThat(owner(type).canRead(actor, target(type))).isTrue();
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", equipment);
        assertThat(owner(type).canRead(actor, target(type))).isFalse();
        SecurityContextHolder.clearContext();
        assertThat(owner(type).canRead(actor, target(type))).isFalse();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-003 绑定后业务失败，真实事务回滚TEMP及全部新引用")
    void businessFailureRollsBackFileActivationAndReference() throws Exception {
        fixture("WRITE");
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .executeWithoutResult(
                                                tx -> {
                                                    files.bind(file, "EQUIPMENT", equipment);
                                                    throw new IllegalStateException("受控后续业务拒绝");
                                                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("TEMP");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=?",
                                Long.class,
                                file))
                .isZero();
    }
}
