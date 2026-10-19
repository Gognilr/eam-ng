package com.plant.eam.asset.app;

import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.*;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Q-547：供后续业务写命令消费的内部来源回执，不是业务写回入口。 */
@Component
@NoDataScope(reason = "Q-547：来源拥有方核真实动作，设备WRITE通过唯一归属方及实时UserScopeApi复核，不返回业务档案")
public class EquipmentBusinessSourceGuard {
    private final List<EquipmentBusinessSourceProvider> sources;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> owners;

    public EquipmentBusinessSourceGuard(
            List<EquipmentBusinessSourceProvider> sources,
            UserScopeApi scopes,
            List<DocScopeApi> owners) {
        this.sources = List.copyOf(sources);
        this.scopes = Objects.requireNonNull(scopes);
        this.owners = List.copyOf(owners);
    }

    public final class Receipt {
        private final Request request;
        private final Authorization authorization;
        private final EquipmentBusinessSourceProvider source;
        private final Authentication authentication;
        private final TransactionSynchronization transaction;

        private Receipt(
                Request request,
                Authorization authorization,
                EquipmentBusinessSourceProvider source,
                Authentication authentication,
                TransactionSynchronization transaction) {
            this.request = request;
            this.authorization = authorization;
            this.source = source;
            this.authentication = authentication;
            this.transaction = transaction;
        }

        public Authorization authorization() {
            return authorization;
        }

        /** 由后续写命令在父锁内及提交前调用；不得跨实际事务借用来源回执。 */
        public void verify() {
            writableTransaction();
            if (!TransactionSynchronizationManager.getSynchronizations().contains(transaction))
                throw denied();
            sameIdentity(authentication, authorization);
            if (!request.docType().equals(source.docType())) throw denied();
            Authorization current = source.verify(request);
            if (!authorization.equals(current)) throw denied();
            validate(current, request, authentication);
            requireWrite(current);
            sameIdentity(authentication, authorization);
        }
    }

    public Receipt require(Request request) {
        writableTransaction();
        if (request == null
                || request.docType() == null
                || request.docType().isBlank()
                || request.docId() == null
                || request.actionInstanceId() == null
                || request.equipmentId() == null
                || request.kind() == null
                || request.payload() == null
                || !request.payload().isObject()) throw new BizException(CommonErrors.BAD_REQUEST);
        var matching =
                sources.stream()
                        .filter(source -> request.docType().equals(source.docType()))
                        .toList();
        if (matching.size() != 1) throw denied();
        var source = matching.getFirst();
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var transaction = new TransactionSynchronization() {};
        TransactionSynchronizationManager.registerSynchronization(transaction);
        Authorization authorization = source.verify(request);
        validate(authorization, request, authentication);
        requireWrite(authorization);
        var result = new Receipt(request, authorization, source, authentication, transaction);
        result.verify();
        return result;
    }

    private void validate(
            Authorization authorization, Request request, Authentication authentication) {
        if (authorization == null
                || !request.equals(authorization.request())
                || authorization.actorId() == null
                || authorization.operatorName() == null
                || authorization.operatorName().isBlank()) throw denied();
        sameIdentity(authentication, authorization);
    }

    private void sameIdentity(Authentication expected, Authorization authorization) {
        if (SecurityContextHolder.getContext().getAuthentication() != expected) throw denied();
        if (expected == null) {
            // Q-546：真实后台上下文由来源拥有方核验；不合成登录主体或信任请求自报执行ID。
            if (authorization.executionId() == null) throw denied();
        } else if (!expected.isAuthenticated()
                || !(expected.getPrincipal() instanceof UserPrincipal user)
                || !authorization.actorId().equals(user.userId())) throw denied();
    }

    private void requireWrite(Authorization authorization) {
        var providers =
                owners.stream().filter(owner -> "EQUIPMENT".equals(owner.docType())).toList();
        if (providers.size() != 1) throw denied();
        UUID id = authorization.request().equipmentId();
        var before = scopes.scopeOf(authorization.actorId(), "EQUIPMENT", true);
        var document =
                providers
                        .getFirst()
                        .scopeOf(id)
                        .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
        var after = scopes.scopeOf(authorization.actorId(), "EQUIPMENT", true);
        for (var filter : Arrays.asList(before, after)) {
            if (filter == null
                    || !authorization.actorId().equals(filter.userId())
                    || !"EQUIPMENT".equals(filter.docType())) throw denied();
            if (!filter.includesDocument(id, document, true))
                throw new BizException(CommonErrors.NOT_FOUND);
        }
    }

    private void writableTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
