package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.app.HazardAccess.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.*;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import com.plant.eam.hazard.api.HazardModel.HazardPhoto;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

@Component
class HazardPhotos implements BusinessFileOwnerProvider {
    private final ObjectProvider<FileApi> files;
    private final ObjectProvider<FileBusinessReferenceApi> refs;
    private final ObjectProvider<VerificationPhotoApi> photos;
    private final ObjectProvider<HazardAccess> access;

    HazardPhotos(
            ObjectProvider<FileApi> files,
            ObjectProvider<FileBusinessReferenceApi> refs,
            ObjectProvider<VerificationPhotoApi> photos,
            ObjectProvider<HazardAccess> access) {
        this.files = files;
        this.refs = refs;
        this.photos = photos;
        this.access = access;
    }

    private record Binding(UUID user, UUID id, boolean mobile)
            implements TransactionSynchronization {}

    public String docType() {
        return DOC;
    }

    private boolean permit(UUID user, UUID id) {
        return TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.getSynchronizations().stream()
                        .anyMatch(
                                v ->
                                        v instanceof Binding b
                                                && b.id().equals(id)
                                                && b.user().equals(user)
                                                && access.getObject()
                                                        .actor(b.mobile())
                                                        .userId()
                                                        .equals(user));
    }

    public UUID requireWrite(UUID user, UUID id) {
        if (!permit(user, id)) throw missing();
        return user;
    }

    public boolean canRead(UUID user, UUID id) {
        var svc = access.getObject();
        try {
            if (permit(user, id)) return true;
            var auth =
                    org.springframework.security.core.context.SecurityContextHolder.getContext()
                            .getAuthentication();
            if (auth == null
                    || !(auth.getPrincipal()
                            instanceof com.plant.eam.common.security.UserPrincipal p)) return false;
            var u = svc.actor(p.deviceId() != null);
            return u.userId().equals(user) && svc.visible(u, id);
        } catch (BizException rejected) {
            return false;
        }
    }

    void bind(UUID user, boolean mobile, UUID id, List<HazardPhoto> input) {
        bind(user, mobile, id, input, false);
    }

    void bind(UUID user, boolean mobile, UUID id, List<HazardPhoto> input, boolean document) {
        if (input.isEmpty()) return;
        if (document && mobile) throw bad();
        TransactionSynchronizationManager.registerSynchronization(new Binding(user, id, mobile));
        var ids = input.stream().map(HazardPhoto::fileId).toList();
        if (new HashSet<>(ids).size() != ids.size()) throw bad();
        for (var p : input.stream().sorted(Comparator.comparing(HazardPhoto::fileId)).toList()) {
            if (mobile
                            && (p.sha256() == null
                                    || !photos.getObject()
                                            .temporary(
                                                    p.fileId(),
                                                    p.sha256().toLowerCase(Locale.ROOT)))
                    || !mobile && p.sha256() != null) throw bad();
            if (!p.fileId().equals(refs.getObject().bind(p.fileId(), DOC, id))) throw missing();
        }
        if (!files.getObject().forDocument(DOC, id).stream()
                .filter(
                        f ->
                                document
                                        ? "HAZARD_DOCUMENT".equals(f.category())
                                        : "PHOTO".equals(f.category())
                                                && f.mimeType() != null
                                                && f.mimeType().startsWith("image/"))
                .map(FileInfo::id)
                .toList()
                .containsAll(ids)) throw bad();
    }
}
