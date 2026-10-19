package com.plant.eam.org.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.org.api.OrgPersonReferenceApi;
import com.plant.eam.org.domain.OrgErrors;
import com.plant.eam.org.spi.OrgPersonReferenceAccessGuard;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@NoDataScope(reason = "Q-494：唯一拥有的访问SPI核当前人员查看权限及ORG_PERSON范围；只锁org自有人员行，前后回执/身份复核")
public class OrgPersonReferenceService implements OrgPersonReferenceApi {
    private final JdbcTemplate jdbc;
    private final List<OrgPersonReferenceAccessGuard> guards;

    public OrgPersonReferenceService(
            JdbcTemplate jdbc, List<OrgPersonReferenceAccessGuard> guards) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.guards = List.copyOf(guards);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID lockActiveVisible(UUID personId) {
        UUID actor = actor();
        if (!TransactionSynchronizationManager.isActualTransactionActive() || guards.size() != 1)
            throw denied();
        access(actor, personId);
        var rows =
                jdbc.query(
                        "select status from sys.org_person where id=? for share",
                        (rs, n) -> rs.getString(1),
                        personId);
        access(actor, personId);
        if (rows.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
        if (!"ACTIVE".equals(rows.getFirst())) throw new BizException(OrgErrors.PERSON_LEFT);
        access(actor, personId);
        return personId;
    }

    private void access(UUID actor, UUID personId) {
        if (!actor.equals(actor())) throw denied();
        var receipt = guards.getFirst().requireReadable(personId);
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
