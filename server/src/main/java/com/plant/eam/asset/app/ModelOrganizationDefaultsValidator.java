package com.plant.eam.asset.app;

import com.plant.eam.attr.spi.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.org.api.OrgUnitVisibleReferenceApi;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@NoDataScope(reason = "Q-490/Q-495：型号写范围复核，组织仅经org拥有的当前授权与共享引用锁API，不读org表")
public class ModelOrganizationDefaultsValidator implements AttrDefaultReferenceValidator {
    private final OrgUnitVisibleReferenceApi organizations;
    private final ModelTemplateReferenceGuard guard;

    public ModelOrganizationDefaultsValidator(
            OrgUnitVisibleReferenceApi organizations, ModelTemplateReferenceGuard guard) {
        this.organizations = organizations;
        this.guard = guard;
    }

    @Override
    public String fieldType() {
        return "REF_ORG";
    }

    @Override
    public boolean supports(AttrDefaultReferenceContext context) {
        return context.modelId() != null;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public AttrDefaultReferenceContext requireAllowed(AttrDefaultReferenceContext context) {
        check(context);
        var targets = new TreeSet<UUID>();
        for (var entry : context.values().entrySet()) {
            if (entry.getValue().equals(context.retainedValues().get(entry.getKey()))) continue;
            targets.add(UUID.fromString(entry.getValue().asString()));
        }
        for (UUID id : targets) {
            UUID receipt = organizations.lockActiveVisible(id);
            check(context);
            if (!id.equals(receipt)) throw denied();
        }
        check(context);
        return context;
    }

    private void check(AttrDefaultReferenceContext context) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || context == null
                || context.modelId() == null
                || !"REF_ORG".equals(context.fieldType())
                || !actor().equals(context.actorId())) throw denied();
        guard.lockWritableTarget(context.classId());
        if (!actor().equals(context.actorId())) throw denied();
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
