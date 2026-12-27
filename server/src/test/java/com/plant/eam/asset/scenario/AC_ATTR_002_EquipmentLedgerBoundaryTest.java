package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.asset.api.EquipmentLedgerSearch;
import com.plant.eam.asset.app.EquipmentLedgerQueryService;
import com.plant.eam.asset.support.EquipmentParameterSupport;
import com.plant.eam.attr.api.EquipmentLedgerFieldsApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.rule.api.ConditionEvaluator;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@DisplayName("AC-ATTR-002 W02 返回参数台账前复核版本、结果、范围与身份")
class AC_ATTR_002_EquipmentLedgerBoundaryTest extends EquipmentParameterSupport {
    @Autowired EquipmentApi equipment;
    @Autowired EquipmentLedgerFieldsApi attributes;
    @Autowired ConditionEvaluator rules;
    @Autowired PermissionApi permissions;
    @Autowired UserScopeApi scopes;
    @Autowired List<DocScopeApi> owners;
    @Autowired PlatformTransactionManager transactions;

    // 不包在单个回滚事务内，另一连接需能读到本测试已提交的虚构数据。
    private static final AtomicInteger CODE = new AtomicInteger(9100000);

    @Override
    protected void pump(UUID id, String code, String name, String domain) {
        super.pump(id, "EQ" + CODE.incrementAndGet(), name, domain);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"value", "version", "index", "template", "scope", "permission", "identity"})
    void refuseChangedWindow(String change) throws Exception {
        grantUserPermission(user.authorUserId(), "asset:class:view");
        authzJdbc.update(
                """
            insert into sys.auth_scope_rule(role_id,access,doc_types,org_scope,specialty_scope)
            values(?,'READ',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','ALL')
            """,
                role);
        UUID parent = null;
        String path = "/";
        for (int level = 1; level <= 2; level++) {
            UUID next = UUID.randomUUID();
            path += next + "/";
            authzJdbc.update(
                    """
                insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code)
                values(?,?,?,?,?,'参数上级','D-A','S-A')
                """,
                    next,
                    parent,
                    path,
                    level,
                    next.toString());
            parent = next;
        }
        authzJdbc.update(
                "update asset.equip_class set parent_id=?,level=3,path=? where id=?",
                parent,
                path + classification + "/",
                classification);
        bind(
                """
             {"fields":[{"code":"power","name":"功率","type":"NUMBER","listable":true}]}
             """,
                "{\"power\":1}");
        authzJdbc.update(
                "update sys.attr_template_version set status='PUBLISHED' where id=?", original);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=?,enabled=true where id=?",
                original,
                template);
        authzJdbc.update(
                """
            insert into sys.attr_field_index(template_version_id,field_path,label,data_type,scope,listable)
            values(?,'power','功率','NUMBER','FIELD',true)
            """,
                original);
        session = login(user.authorUsername(), user.authorPassword());
        var other = login(user.approverUsername(), user.approverPassword());
        var called = new AtomicBoolean();
        // 仅在第一页实物已可读、返回前复核前切入。底层授权、查询和复核均走真实实现。
        var providers = new ArrayList<>(owners);
        var real =
                providers.stream()
                        .filter(o -> "EQUIPMENT".equals(o.docType()))
                        .findFirst()
                        .orElseThrow();
        providers.remove(real);
        providers.add(
                new DocScopeApi() {
                    public String docType() {
                        return real.docType();
                    }

                    public Optional<DocumentScope> scopeOf(UUID id) {
                        var scope = real.scopeOf(id);
                        assertThat(id).isEqualTo(asset);
                        if (called.compareAndSet(false, true)) {
                            if ("identity".equals(change))
                                SecurityContextHolder.setContext(
                                        (SecurityContext)
                                                other.getAttribute("SPRING_SECURITY_CONTEXT"));
                            else CompletableFuture.runAsync(() -> commit(change)).join();
                        }
                        return scope;
                    }
                });
        var service =
                new EquipmentLedgerQueryService(
                        authzJdbc, permissions, scopes, providers, equipment, attributes, rules);
        var request =
                new EquipmentLedgerSearch(
                        classification, null, null, original, List.of("power"), null, null, 1, 20);
        var reader = new TransactionTemplate(transactions);
        reader.setReadOnly(true);
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            assertThatThrownBy(() -> reader.execute(tx -> service.search(request)))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e ->
                                    assertThat(e.status().value())
                                            .isEqualTo(
                                                    Set.of("permission", "identity")
                                                                    .contains(change)
                                                            ? 403
                                                            : 404));
            assertThat(called).isTrue();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void commit(String change) {
        new TransactionTemplate(transactions)
                .executeWithoutResult(
                        tx -> {
                            int changed =
                                    switch (change) {
                                        case "value" ->
                                                authzJdbc.update(
                                                        "update asset.equipment set attrs='{\"power\":2}' where id=?",
                                                        asset);
                                        case "version" ->
                                                authzJdbc.update(
                                                        "update asset.equipment set attr_version_id=null where id=?",
                                                        asset);
                                        case "template" ->
                                                authzJdbc.update(
                                                        "update sys.attr_template set enabled=false where id=?",
                                                        template);
                                        case "index" ->
                                                authzJdbc.update(
                                                        "update sys.attr_field_index set listable=false where template_version_id=?",
                                                        original);
                                        case "scope" ->
                                                authzJdbc.update(
                                                        "update sys.auth_scope_rule set org_scope='ALL' where role_id=? and 'EQUIPMENT'=any(doc_types)",
                                                        role);
                                        case "permission" ->
                                                authzJdbc.update(
                                                        "delete from sys.auth_role_permission where role_id=? and permission_code='asset:class:view'",
                                                        role);
                                        default -> throw new AssertionError();
                                    };
                            assertThat(changed).isPositive();
                            if ("scope".equals(change))
                                assertThat(
                                                authzJdbc.update(
                                                        "update sys.auth_version set version=version+1 where id=1"))
                                        .isOne();
                        });
    }
}
