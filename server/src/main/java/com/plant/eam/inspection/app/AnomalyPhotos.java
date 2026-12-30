package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.*;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import com.plant.eam.inspection.domain.InspectionErrors;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

@Component
class AnomalyPhotos implements BusinessFileOwnerProvider {
    private final ObjectProvider<InspectionAccess> access;
    private final ObjectProvider<AnomalyAccess> visibility;
    private final ObjectProvider<AnomalyStore> stores;
    private final ObjectProvider<FileBusinessReferenceApi> refs;
    private final ObjectProvider<FileApi> files;

    AnomalyPhotos(
            ObjectProvider<InspectionAccess> access,
            ObjectProvider<AnomalyAccess> visibility,
            ObjectProvider<AnomalyStore> stores,
            ObjectProvider<FileBusinessReferenceApi> refs,
            ObjectProvider<FileApi> files) {
        this.access = access;
        this.visibility = visibility;
        this.stores = stores;
        this.refs = refs;
        this.files = files;
    }

    public String docType() {
        return DOC;
    }

    private record Binding(UUID actor, UUID key) implements TransactionSynchronization {}

    private boolean binding(UUID actor, UUID key) {
        return TransactionSynchronizationManager.isSynchronizationActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                && TransactionSynchronizationManager.getSynchronizations()
                        .contains(new Binding(actor, key))
                && access.getObject().actor().userId().equals(actor);
    }

    public UUID requireWrite(UUID actor, UUID key) {
        if (!binding(actor, key)) throw missing();
        visibility.getObject().require(stores.getObject().get(key, false), true);
        return actor;
    }

    public boolean canRead(UUID actor, UUID key) {
        try {
            return binding(actor, key)
                    || actor.equals(access.getObject().require(VIEW).userId())
                            && visibility
                                    .getObject()
                                    .allowed(stores.getObject().get(key, false), false)
                            && actor.equals(access.getObject().require(VIEW).userId());
        } catch (BizException unavailable) {
            return false;
        }
    }

    void bind(UUID actor, UUID key, List<UUID> photos) {
        if (photos.isEmpty()) return;
        var binding = new Binding(actor, key);
        TransactionSynchronizationManager.registerSynchronization(binding);
        var api = files.getObject();
        var used = api.forDocument(DOC, key).stream().map(FileInfo::id).toList();
        if (!Collections.disjoint(used, photos)) throw new BizException(InspectionErrors.PHOTO);
        for (var id : photos.stream().sorted().toList())
            if (!id.equals(refs.getObject().bind(id, DOC, key))) throw missing();
        var verified =
                api.forDocument(DOC, key).stream()
                        .filter(
                                f ->
                                        "PHOTO".equals(f.category())
                                                && f.mimeType() != null
                                                && f.mimeType().startsWith("image/"))
                        .map(FileInfo::id)
                        .toList();
        if (!verified.containsAll(photos)) throw new BizException(InspectionErrors.PHOTO);
    }
}
