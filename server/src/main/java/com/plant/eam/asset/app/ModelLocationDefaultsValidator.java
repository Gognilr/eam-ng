package com.plant.eam.asset.app;

import com.plant.eam.asset.api.LocationApi;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.spi.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@NoDataScope(reason = "Q-490/Q-493：位置拥有方API核当前可见范围，新增ACTIVE目标共享锁；来源旧值证明仅来自attr型号上下文")
public class ModelLocationDefaultsValidator implements AttrDefaultReferenceValidator {
    private final JdbcTemplate jdbc;
    private final LocationApi locations;
    private final ModelTemplateReferenceGuard guard;

    public ModelLocationDefaultsValidator(
            JdbcTemplate jdbc, LocationApi locations, ModelTemplateReferenceGuard guard) {
        this.jdbc = jdbc;
        this.locations = locations;
        this.guard = guard;
    }

    @Override
    public String fieldType() {
        return "REF_LOCATION";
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
            var visible = locations.get(id);
            check(context);
            if (visible == null || !id.equals(visible.id())) throw denied();
            var rows =
                    jdbc.query(
                            "select status from asset.location where id=? for share",
                            (rs, n) -> rs.getString(1),
                            id);
            check(context);
            var after = locations.get(id);
            check(context);
            if (after == null || !id.equals(after.id()) || rows.size() != 1) throw denied();
            if (!"ACTIVE".equals(rows.getFirst()) || !"ACTIVE".equals(after.status()))
                throw new BizException(AssetErrors.LOCATION_ACTION_INVALID);
        }
        check(context);
        return context;
    }

    private void check(AttrDefaultReferenceContext context) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || context == null
                || context.modelId() == null
                || !"REF_LOCATION".equals(context.fieldType())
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
