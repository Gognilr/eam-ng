package com.plant.eam.file.app;

import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import com.plant.eam.file.spi.PrivateFileOwnerProvider;
import com.plant.eam.iam.api.CurrentUserApi;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@NoDataScope(reason = "Q-491/Q-496：文件拥有方仅锁自有元数据，当前上传人TEMP或当前业务拥有方本对象绑定；绑定对象独立写范围回执前后核验")
public class FileBusinessReferenceService implements FileBusinessReferenceApi {
    private final JdbcTemplate jdbc;
    private final CurrentUserApi users;
    private final List<BusinessFileOwnerProvider> owners;
    private final List<PrivateFileOwnerProvider> privateOwners;
    private final Ids ids;
    private final Clock clock;

    public FileBusinessReferenceService(
            JdbcTemplate jdbc,
            CurrentUserApi users,
            List<BusinessFileOwnerProvider> owners,
            List<PrivateFileOwnerProvider> privateOwners,
            Ids ids,
            Clock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.owners = List.copyOf(owners);
        this.privateOwners = List.copyOf(privateOwners);
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID requireAttachable(UUID fileId, String docType, UUID docId) {
        UUID actor = actor();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || fileId == null
                || docId == null) throw denied();
        var owner = owner(actor, docType);
        var file = locked(fileId);
        same(actor);
        var refs =
                jdbc.query(
                        "select doc_type,doc_id,removed from sys.file_ref where file_id=? for share",
                        (rs, n) ->
                                new Reference(
                                        rs.getString(1),
                                        rs.getObject(2, UUID.class),
                                        rs.getBoolean(3)),
                        fileId);
        same(actor);
        if ("TEMP".equals(file.status())) {
            if (!actor.equals(file.uploader()) || !refs.isEmpty()) throw notFound();
        } else if ("ACTIVE".equals(file.status())) {
            if (refs.isEmpty()
                    || refs.stream()
                            .anyMatch(r -> !docType.equals(r.type()) || !docId.equals(r.id()))
                    || refs.stream().noneMatch(r -> !r.removed())
                    || !owner.canRead(actor, docId)) throw notFound();
        } else throw notFound();
        same(actor);
        return fileId;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID bind(UUID fileId, String docType, UUID docId) {
        UUID actor = actor();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        var owner = owner(actor, docType);
        writable(actor, owner, docId);
        requireAttachable(fileId, docType, docId);
        var file = locked(fileId);
        same(actor);
        if ("TEMP".equals(file.status())) {
            var time = OffsetDateTime.now(clock);
            jdbc.update(
                    "insert into sys.file_ref(id,created_at,created_by,updated_at,updated_by,version,file_id,doc_type,doc_id,category,sort,removed) values(?,?,?,?,?,0,?,?,?,?,0,false)",
                    ids.newId(),
                    time,
                    actor,
                    time,
                    actor,
                    fileId,
                    docType,
                    docId,
                    file.category());
            if (jdbc.update(
                            "update sys.file_object set status='ACTIVE',updated_at=?,updated_by=?,version=version+1 where id=? and uploader_id=? and status='TEMP'",
                            time,
                            actor,
                            fileId,
                            actor)
                    != 1) throw notFound();
        }
        writable(actor, owner, docId);
        requireAttachable(fileId, docType, docId);
        same(actor);
        return fileId;
    }

    private ObjectRow locked(UUID id) {
        var rows =
                jdbc.query(
                        "select uploader_id,category,status from sys.file_object where id=? for update",
                        (rs, n) ->
                                new ObjectRow(
                                        rs.getObject(1, UUID.class),
                                        rs.getString(2),
                                        rs.getString(3)),
                        id);
        if (rows.size() != 1) throw notFound();
        return rows.getFirst();
    }

    private BusinessFileOwnerProvider owner(UUID actor, String docType) {
        for (var candidate : privateOwners) {
            boolean conflict = Objects.equals(docType, candidate.docType());
            same(actor);
            if (conflict) throw denied();
        }
        var matches = new ArrayList<BusinessFileOwnerProvider>();
        for (var candidate : owners) {
            if (Objects.equals(docType, candidate.docType())) matches.add(candidate);
            same(actor);
        }
        if (matches.isEmpty()) throw notFound();
        if (matches.size() != 1) throw denied();
        return matches.getFirst();
    }

    private void writable(UUID actor, BusinessFileOwnerProvider owner, UUID id) {
        same(actor);
        UUID receipt = owner.requireWrite(actor, id);
        if (!actor.equals(receipt)) throw denied();
        same(actor);
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (!p.userId().equals(users.current().id())) throw denied();
        return p.userId();
    }

    private void same(UUID actor) {
        if (!actor.equals(actor())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException notFound() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private record ObjectRow(UUID uploader, String category, String status) {}

    private record Reference(String type, UUID id, boolean removed) {}
}
