package com.plant.eam.authz.app;

import com.plant.eam.audit.spi.SignatureScopePort;
import com.plant.eam.audit.spi.TrackedEntityScopeProvider;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class SignatureScopeAdapter implements SignatureScopePort {
    private final DataScopeChecker scopes;
    private final List<TrackedEntityScopeProvider> entities;

    SignatureScopeAdapter(DataScopeChecker scopes, List<TrackedEntityScopeProvider> entities) {
        this.scopes = scopes;
        this.entities = entities;
    }

    public void requireRead(String type, UUID id) {
        scopes.requireRead(type, id);
    }

    public void requireWrite(String type, UUID id) {
        scopes.requireWrite(type, id);
    }

    public void requireEntityRead(String type, UUID id) {
        var definitions = entities.stream().filter(d -> type.equals(d.entityType())).toList();
        if (definitions.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
        definitions.getFirst().requireRead(id);
    }
}
