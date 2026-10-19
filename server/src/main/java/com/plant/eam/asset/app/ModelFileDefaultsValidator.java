package com.plant.eam.asset.app;

import com.plant.eam.attr.spi.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@NoDataScope(reason = "Q-491/Q-496：型号当前写范围复核，只经file拥有API锁/绑定默认附件，类别来自实际文件对象")
public class ModelFileDefaultsValidator implements AttrDefaultReferenceValidator {
    private final FileBusinessReferenceApi files;
    private final ModelTemplateReferenceGuard guard;

    public ModelFileDefaultsValidator(
            FileBusinessReferenceApi files, ModelTemplateReferenceGuard guard) {
        this.files = files;
        this.guard = guard;
    }

    @Override
    public String fieldType() {
        return "FILE";
    }

    @Override
    public boolean supports(AttrDefaultReferenceContext context) {
        return context.modelId() != null;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public AttrDefaultReferenceContext requireAllowed(AttrDefaultReferenceContext context) {
        check(context);
        for (UUID id : targets(context)) {
            UUID receipt = files.requireAttachable(id, "ASSET_MODEL", context.modelId());
            check(context);
            if (!id.equals(receipt)) throw denied();
        }
        return context;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public AttrDefaultReferenceContext bind(AttrDefaultReferenceContext context) {
        check(context);
        for (UUID id : targets(context)) {
            UUID receipt = files.bind(id, "ASSET_MODEL", context.modelId());
            check(context);
            if (!id.equals(receipt)) throw denied();
        }
        return requireAllowed(context);
    }

    private Set<UUID> targets(AttrDefaultReferenceContext context) {
        var result = new TreeSet<UUID>();
        for (var value : context.values().values())
            for (var id : value) result.add(UUID.fromString(id.asString()));
        return result;
    }

    private void check(AttrDefaultReferenceContext context) {
        if (context == null
                || context.modelId() == null
                || !"FILE".equals(context.fieldType())
                || !actor().equals(context.actorId())
                || !TransactionSynchronizationManager.isActualTransactionActive()) throw denied();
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
