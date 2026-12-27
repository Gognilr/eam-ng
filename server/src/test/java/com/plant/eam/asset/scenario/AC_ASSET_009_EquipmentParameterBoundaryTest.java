package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.asset.app.EquipmentParameterQueryService;
import com.plant.eam.asset.app.EquipmentParameterReferences;
import com.plant.eam.asset.support.EquipmentParameterSupport;
import com.plant.eam.attr.api.EquipmentParameterApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@DisplayName("AC-ASSET-009 W03 参数读取中切换身份或并发改变来源，拒绝返回旧结果")
class AC_ASSET_009_EquipmentParameterBoundaryTest extends EquipmentParameterSupport {
    @Autowired EquipmentApi equipment;
    @Autowired EquipmentParameterApi attributes;
    @Autowired EquipmentParameterReferences references;
    @Autowired UserScopeApi scopes;
    @Autowired List<DocScopeApi> owners;
    @Autowired PlatformTransactionManager transactions;

    // 独立已提交夹具供第二连接更新，随临时库销毁。
    private static final AtomicInteger CODE = new AtomicInteger(8100000);

    @Override
    protected void pump(UUID id, String code, String name, String domain) {
        super.pump(id, "EQ" + CODE.incrementAndGet(), name, domain);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "version",
                "binding",
                "value",
                "scope",
                "permission",
                "identity",
                "template"
            })
    void refusesChangedSource(String change) throws Exception {
        bind(
                """
                {"fields":[{"code":"a","name":"参数","type":"TEXT"}]}""",
                """
                {"a":"原始值"}""");
        var other = login(user.approverUsername(), user.approverPassword());
        var triggered = new AtomicBoolean();
        EquipmentParameterApi barrier =
                (classId, version, values) -> {
                    var result = attributes.read(classId, version, values);
                    if (triggered.compareAndSet(false, true)) {
                        assertThat(result).isPresent();
                        if (change.equals("identity"))
                            SecurityContextHolder.setContext(
                                    (SecurityContext)
                                            other.getAttribute("SPRING_SECURITY_CONTEXT"));
                        else CompletableFuture.runAsync(() -> commitChange(change)).join();
                    }
                    return result;
                };
        expectRejected(barrier, Set.of("identity", "permission").contains(change) ? 403 : 404);
        assertThat(triggered).isTrue();
    }

    @Test
    void losesAccessToReferencedEquipmentBeforeReturn() throws Exception {
        var target = UUID.randomUUID();
        pump(target, "EQ0000002", "原可见设备", "D-A");
        bind(
                """
                {"fields":[{"code":"eq","name":"配套","type":"REF_EQUIPMENT"}]}""",
                """
                {"eq":"%s"}"""
                        .formatted(target));
        parameters()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parameters[0].values[0]").value("原可见设备"));
        var calls = new AtomicInteger();
        EquipmentParameterApi barrier =
                (classId, version, values) -> {
                    var result = attributes.read(classId, version, values);
                    if (calls.incrementAndGet() == 2) {
                        int changed =
                                CompletableFuture.supplyAsync(
                                                () ->
                                                        authzJdbc.update(
                                                                "update asset.equipment set domain_code='D-B' where id=?",
                                                                target))
                                        .join();
                        assertThat(changed).isOne();
                    }
                    return result;
                };
        expectRejected(barrier, 404);
        assertThat(calls.get()).isEqualTo(2);
        parameters()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parameters[0].values").isEmpty());
    }

    private void expectRejected(EquipmentParameterApi barrier, int expected) {
        var service =
                new EquipmentParameterQueryService(
                        authzJdbc, equipment, scopes, owners, barrier, references);
        var reader = new TransactionTemplate(transactions);
        reader.setReadOnly(true);
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            assertThatThrownBy(() -> reader.execute(status -> service.get(asset)))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.status().value()).isEqualTo(expected));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void commitChange(String change) {
        new TransactionTemplate(transactions)
                .executeWithoutResult(
                        status -> {
                            changeSource(change);
                            // 授权服务在变更规则的同一事务中推进版本，读取时按新版本重新计算范围。
                            if ("scope".equals(change))
                                assertThat(
                                                authzJdbc.update(
                                                        "update sys.auth_version set version=version+1 where id=1"))
                                        .isOne();
                        });
    }

    private void changeSource(String change) {
        int count =
                switch (change) {
                    case "version" ->
                            authzJdbc.update(
                                    "update asset.equipment set version=version+1 where id=?",
                                    asset);
                    case "binding" ->
                            authzJdbc.update(
                                    "update asset.equipment set attr_version_id=null where id=?",
                                    asset);
                    case "value" ->
                            authzJdbc.update(
                                    "update asset.equipment set attrs='{}' where id=?", asset);
                    case "scope" ->
                            authzJdbc.update(
                                    "update sys.auth_scope_rule set org_scope='ALL' where role_id=? and 'EQUIPMENT'=any(doc_types)",
                                    role);
                    case "permission" ->
                            authzJdbc.update(
                                    "delete from sys.auth_role_permission where role_id=? and permission_code='asset:equipment:view'",
                                    role);
                    case "template" ->
                            authzJdbc.update(
                                    "update sys.attr_template set target_ref=? where id=?",
                                    UUID.randomUUID().toString(),
                                    template);
                    default -> throw new AssertionError();
                };
        assertThat(count).isPositive();
    }
}
