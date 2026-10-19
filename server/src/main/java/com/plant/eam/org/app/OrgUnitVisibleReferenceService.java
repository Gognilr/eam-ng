package com.plant.eam.org.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.org.api.*;
import com.plant.eam.org.domain.OrgErrors;
import com.plant.eam.org.spi.OrgUnitReferenceAccessGuard;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@NoDataScope(reason = "Q-495：唯一访问SPI核sys:org:view及ORG_UNIT目标READ；复用org拥有的启用共享锁，前后同一身份")
public class OrgUnitVisibleReferenceService implements OrgUnitVisibleReferenceApi {
    private final OrgUnitReferenceApi references;
    private final List<OrgUnitReferenceAccessGuard> guards;

    public OrgUnitVisibleReferenceService(
            OrgUnitReferenceApi references, List<OrgUnitReferenceAccessGuard> guards) {
        this.references = Objects.requireNonNull(references);
        this.guards = List.copyOf(guards);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID lockActiveVisible(UUID id) {
        UUID actor = actor();
        if (!TransactionSynchronizationManager.isActualTransactionActive() || guards.size() != 1)
            throw denied();
        access(actor, id);
        boolean active = references.lockActive(id);
        access(actor, id);
        if (!active) throw new BizException(OrgErrors.UNIT_REFERENCE_DISABLED);
        access(actor, id);
        return id;
    }

    private void access(UUID actor, UUID id) {
        if (!actor.equals(actor())) throw denied();
        UUID receipt = guards.getFirst().requireReadable(id);
        if (!actor.equals(receipt) || !actor.equals(actor())) throw denied();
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
