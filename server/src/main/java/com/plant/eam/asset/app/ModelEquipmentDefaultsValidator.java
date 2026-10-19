package com.plant.eam.asset.app;

import com.plant.eam.asset.api.EquipmentApi;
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
@NoDataScope(reason = "Q-499/Q-501：真实EquipmentApi核设备READ/权限，自有目标行共享锁；历史证明来自attr服务端首次型号快照")
public class ModelEquipmentDefaultsValidator implements AttrDefaultReferenceValidator {
    // hardcode-ok: Q-499负责人明确的新引用状态资格，不按在册台数推导。
    private static final Set<String> REFERENCE_STATES =
            Set.of("RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED");
    private final JdbcTemplate jdbc;
    private final EquipmentApi equipment;
    private final ModelTemplateReferenceGuard guard;

    public ModelEquipmentDefaultsValidator(
            JdbcTemplate jdbc, EquipmentApi equipment, ModelTemplateReferenceGuard guard) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.equipment = Objects.requireNonNull(equipment);
        this.guard = Objects.requireNonNull(guard);
    }

    @Override
    public String fieldType() {
        return "REF_EQUIPMENT";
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
            var before = equipment.get(id);
            check(context);
            if (before == null || !id.equals(before.id())) throw denied();
            var locked =
                    jdbc.query(
                            "select use_status from asset.equipment where id=? for share",
                            (rs, n) -> rs.getString(1),
                            id);
            check(context);
            var after = equipment.get(id);
            check(context);
            if (after == null || !id.equals(after.id()) || locked.size() != 1) throw denied();
            if (!REFERENCE_STATES.contains(locked.getFirst())
                    || !REFERENCE_STATES.contains(after.useStatus()))
                throw new BizException(AssetErrors.EQUIPMENT_REFERENCE_INVALID);
        }
        check(context);
        return context;
    }

    private void check(AttrDefaultReferenceContext context) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || context == null
                || context.modelId() == null
                || !"REF_EQUIPMENT".equals(context.fieldType())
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
