package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.app.EquipmentBusinessSourceGuard;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.*;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.*;
import tools.jackson.databind.json.JsonMapper;

/** 受控来源/范围及事务同步元数据，只验证来源边界，不证明真实PG事务/源业务或后台身份。 */
@DisplayName("AC-ASSET-003 Q-547业务来源授权边界，受控提供方单元证据")
class AC_ASSET_003_BusinessSourceGuardTest {
    UUID actor = UUID.randomUUID(), equipment = UUID.randomUUID();
    EquipmentBusinessSourceProvider source = mock(EquipmentBusinessSourceProvider.class);
    UserScopeApi scopes = mock(UserScopeApi.class);
    DocScopeApi owner = mock(DocScopeApi.class);
    Request request =
            new Request(
                    "TEST_SOURCE",
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    equipment,
                    WriteKind.USE_STATUS,
                    new JsonMapper().createObjectNode().put("status", "UNDER_REPAIR"));
    Authorization authorized = new Authorization(request, actor, "测试操作者", "TEST-1", null);

    @BeforeEach
    void setup() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        identity(actor);
        when(source.docType()).thenReturn("TEST_SOURCE");
        when(source.verify(request)).thenReturn(authorized);
        when(owner.docType()).thenReturn("EQUIPMENT");
        when(owner.scopeOf(equipment))
                .thenReturn(
                        Optional.of(
                                new DocumentScope(
                                        Set.of(UUID.randomUUID()), "S", "D", true, true, true)));
        when(scopes.scopeOf(actor, "EQUIPMENT", true))
                .thenReturn(new ScopeFilter(actor, "EQUIPMENT", Set.of(), true));
    }

    void identity(UUID user) {
        var principal = new UserPrincipal(user, null, null, "test", false, List.of());
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        TransactionSynchronizationManager.clear();
    }

    EquipmentBusinessSourceGuard guard(List<EquipmentBusinessSourceProvider> sources) {
        return new EquipmentBusinessSourceGuard(sources, scopes, List.of(owner));
    }

    @Test
    @DisplayName("AC-ASSET-003 来源授权及设备WRITE通过，无设备手工权限仍可取得事务来源回执")
    void acceptsAuthorizedSourceWithoutManualPermission() {
        var receipt = guard(List.of(source)).require(request);
        assertThat(receipt).isNotNull();
        assertThat(receipt.authorization()).isEqualTo(authorized);
        receipt.verify();
    }

    @Test
    @DisplayName("AC-ASSET-003 来源缺失或重复失败关闭")
    void refusesMissingOrDuplicateSource() {
        assertThatThrownBy(() -> guard(List.of()).require(request))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> guard(List.of(source, source)).require(request))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("AC-ASSET-003 来源回执不能替换设备/动作/载荷或在线操作者")
    void refusesUnboundReceipt() {
        when(source.verify(request))
                .thenReturn(new Authorization(request, UUID.randomUUID(), "其他人", "TEST-1", null));
        assertThatThrownBy(() -> guard(List.of(source)).require(request))
                .isInstanceOf(BizException.class);
        var other =
                new Request(
                        request.docType(),
                        request.docId(),
                        UUID.randomUUID(),
                        equipment,
                        request.kind(),
                        request.payload());
        when(source.verify(request))
                .thenReturn(new Authorization(other, actor, "测试操作者", "TEST-1", null));
        assertThatThrownBy(() -> guard(List.of(source)).require(request))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("AC-ASSET-003 回执不允许跨事务/只读事务/晚变来源或范围")
    void rechecksSourceAndTransaction() {
        var receipt = guard(List.of(source)).require(request);
        assertThat(receipt).isNotNull();
        when(source.verify(request)).thenReturn(null);
        assertThatThrownBy(receipt::verify).isInstanceOf(BizException.class);
        when(source.verify(request)).thenReturn(authorized);
        when(scopes.scopeOf(actor, "EQUIPMENT", true))
                .thenReturn(new ScopeFilter(actor, "EQUIPMENT", List.of(), Set.of()));
        assertThatThrownBy(receipt::verify).isInstanceOf(BizException.class);
        when(scopes.scopeOf(actor, "EQUIPMENT", true))
                .thenReturn(new ScopeFilter(actor, "EQUIPMENT", Set.of(), true));
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(true);
        assertThatThrownBy(receipt::verify).isInstanceOf(BizException.class);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.initSynchronization();
        assertThatThrownBy(receipt::verify).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("AC-ASSET-003 空登录上下文只接受拥有方核验的真实后台执行回执，匿名不放行")
    void requiresBackgroundExecutionReceipt() {
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> guard(List.of(source)).require(request))
                .isInstanceOf(BizException.class);
        var background = new Authorization(request, actor, "源任务操作者", "TEST-1", UUID.randomUUID());
        when(source.verify(request)).thenReturn(background);
        var receipt = guard(List.of(source)).require(request);
        assertThat(receipt).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        identity(actor);
        assertThatThrownBy(receipt::verify).isInstanceOf(BizException.class);
    }
}
