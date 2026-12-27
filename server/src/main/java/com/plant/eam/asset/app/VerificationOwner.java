package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.VerificationCommandService.*;

import com.plant.eam.asset.app.VerificationSourceStore.Source;
import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import com.plant.eam.file.api.VerificationPhotoApi;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

/** Q-692 文件模块实时回问单据拥有方。草稿不向 Web 或其他复核人开放。 */
@Component
class VerificationOwner implements BusinessFileOwnerProvider {
    private final VerificationSourceStore sources;
    private final VerificationStore records;
    private final ObjectProvider<VerificationIdentity> identity;
    private final ObjectProvider<VerificationAccess> access;
    private final VerificationPhotoApi photos;

    VerificationOwner(
            VerificationSourceStore sources,
            VerificationStore records,
            ObjectProvider<VerificationIdentity> identity,
            ObjectProvider<VerificationAccess> access,
            VerificationPhotoApi photos) {
        this.sources = sources;
        this.records = records;
        this.identity = identity;
        this.access = access;
        this.photos = photos;
    }

    public String docType() {
        return "ASSET_VERIFY";
    }

    boolean intact(Source source) {
        return photos.bound(
                source.id(), source.actor(), source.device(), source.origin().digests());
    }

    boolean visible(UUID actor, Source source) {
        var origin = source.origin();
        return access.getObject().readable(actor, origin.input(), origin.evidence());
    }

    @Override
    public boolean canRead(UUID actor, UUID id) {
        try {
            var source = sources.find(id, null).orElseThrow(VerificationCommandService::missing);
            // P3 bind 激活每一张后回问。在本事务内只能核实已绑定的原清单前缀。
            if (!source.submitted()) {
                var active = binding(actor, source);
                return active != null && photos.bound(id, actor, source.device(), active.expected);
            }
            if (!actor.equals(identity.getObject().web())
                    || !visible(actor, source)
                    || !source.matches(records.get(id, false))
                    || !intact(source)) return false;
            return actor.equals(identity.getObject().web()) && visible(actor, source);
        } catch (BizException denied) {
            return false;
        }
    }

    private static final class Binding implements TransactionSynchronization {
        private final Source source;
        private final Map<UUID, String> expected = new LinkedHashMap<>();

        Binding(Source source) {
            this.source = source;
        }
    }

    void bind(Source source, FileBusinessReferenceApi files) {
        if (source.origin().photos().isEmpty()) return;
        var active = new Binding(source);
        TransactionSynchronizationManager.registerSynchronization(active);
        for (var photo : source.origin().photos()) {
            active.expected.put(photo.fileId(), photo.sha256());
            if (!photo.fileId().equals(files.bind(photo.fileId(), docType(), source.id())))
                throw missing();
        }
        if (!intact(source)) throw missing();
    }

    private Binding binding(UUID actor, Source source) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || source.submitted()
                || !actor.equals(source.actor())) return null;
        for (var sync : TransactionSynchronizationManager.getSynchronizations()) {
            if (sync instanceof Binding active
                    && active.source.equals(source)
                    && source.owns(identity.getObject().mobile(null))
                    && visible(actor, source)) return active;
        }
        return null;
    }

    @Override
    public UUID requireWrite(UUID actor, UUID id) {
        var source = sources.find(id, null).orElseThrow(VerificationCommandService::missing);
        if (binding(actor, source) == null) throw missing();
        return actor;
    }
}
