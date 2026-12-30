package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.*;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import com.plant.eam.inspection.api.AnomalyModel.AnomalyPhoto;
import com.plant.eam.inspection.domain.ExecutionRules.Photo;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;
import org.springframework.transaction.support.*;

@Configuration(proxyBeanMethods = false)
class FieldEvidence {
    private record Permit(UUID actor, UUID key, String type)
            implements TransactionSynchronization {}

    private record Owner(String docType, ObjectProvider<FieldDesk> desk)
            implements BusinessFileOwnerProvider {
        boolean permit(UUID actor, UUID id) {
            return TransactionSynchronizationManager.isSynchronizationActive()
                    && TransactionSynchronizationManager.getSynchronizations()
                            .contains(new Permit(actor, id, docType));
        }

        public UUID requireWrite(UUID actor, UUID id) {
            if (!permit(actor, id)) throw missing();
            return actor;
        }

        public boolean canRead(UUID actor, UUID id) {
            try {
                return permit(actor, id) || desk.getObject().visible(actor, docType, id);
            } catch (BizException rejected) {
                return false;
            }
        }
    }

    @Bean
    BusinessFileOwnerProvider specialPhotos(ObjectProvider<FieldDesk> desk) {
        return new Owner("SPECIAL_CHECK", desk);
    }

    @Bean
    BusinessFileOwnerProvider carePhotos(ObjectProvider<FieldDesk> desk) {
        return new Owner("INSP_CARE", desk);
    }

    private final ObjectProvider<FileBusinessReferenceApi> files;
    private final ObjectProvider<FileApi> api;
    private final InspectionPhotos mobile;

    FieldEvidence(
            ObjectProvider<FileBusinessReferenceApi> files,
            ObjectProvider<FileApi> api,
            InspectionPhotos mobile) {
        this.files = files;
        this.api = api;
        this.mobile = mobile;
    }

    List<UUID> verify(boolean terminal, List<AnomalyPhoto> photos) {
        var ids = photos.stream().map(AnomalyPhoto::fileId).toList();
        if (new HashSet<>(ids).size() != ids.size()) throw bad();
        if (terminal) {
            if (photos.stream().anyMatch(p -> p.sha256() == null)) throw bad();
            mobile.verify(
                    photos.stream()
                            .map(p -> new Photo(p.fileId(), p.sha256().toLowerCase(Locale.ROOT)))
                            .toList());
        }
        return ids;
    }

    void bind(UUID actor, String type, UUID id, List<UUID> photos) {
        if (photos.isEmpty()) return;
        TransactionSynchronizationManager.registerSynchronization(new Permit(actor, id, type));
        if (api.getObject().forDocument(type, id).stream()
                .anyMatch(file -> photos.contains(file.id()))) throw changed();
        for (UUID photo : photos.stream().sorted().toList())
            if (!photo.equals(files.getObject().bind(photo, type, id))) throw missing();
        if (!api.getObject().forDocument(type, id).stream()
                .filter(
                        f ->
                                "PHOTO".equals(f.category())
                                        && f.mimeType() != null
                                        && f.mimeType().startsWith("image/"))
                .map(FileInfo::id)
                .toList()
                .containsAll(photos)) throw bad();
    }
}
