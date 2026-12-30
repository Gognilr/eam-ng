package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.domain.ExecutionRules.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.file.api.*;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import com.plant.eam.inspection.domain.InspectionErrors;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

/** 一次打卡或交点的原照片集合。仅写入这笔原操作的事务有绑定资格。 */
@Component
@NoDataScope(reason = "仅按操作号回问任务真实范围和记录权限，写入另核原人原机分片、原始摘要和事务")
class InspectionPhotos implements BusinessFileOwnerProvider {
    private final ObjectProvider<InspectionAccess> access;
    private final ObjectProvider<InspectionTasks> tasks;
    private final ObjectProvider<FileBusinessReferenceApi> files;
    private final VerificationPhotoApi mobile;
    private final JdbcTemplate db;

    InspectionPhotos(
            ObjectProvider<InspectionAccess> access,
            ObjectProvider<InspectionTasks> tasks,
            ObjectProvider<FileBusinessReferenceApi> files,
            VerificationPhotoApi mobile,
            JdbcTemplate db) {
        this.access = access;
        this.tasks = tasks;
        this.files = files;
        this.mobile = mobile;
        this.db = db;
    }

    public String docType() {
        return "INSP_EXECUTION";
    }

    private record Binding(UUID actor, UUID device, UUID operation)
            implements TransactionSynchronization {}

    private boolean binding(UUID actor, UUID operation) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) return false;
        var user = access.getObject().actor();
        return actor.equals(user.userId())
                && user.deviceId() != null
                && TransactionSynchronizationManager.getSynchronizations()
                        .contains(new Binding(actor, user.deviceId(), operation));
    }

    public UUID requireWrite(UUID actor, UUID id) {
        if (!binding(actor, id)) throw missing();
        return actor;
    }

    public boolean canRead(UUID actor, UUID id) {
        try {
            if (binding(actor, id)) return true;
            if (!actor.equals(access.getObject().require(FieldAccess.RECORD).userId()))
                return false;
            var rows =
                    db.queryForList(
                            "select task_id from inspection.execution where op_id=?",
                            UUID.class,
                            id);
            return rows.size() == 1
                    && tasks.getObject().visible(rows.getFirst())
                    && actor.equals(access.getObject().require(FieldAccess.RECORD).userId());
        } catch (BizException denied) {
            return false;
        }
    }

    void verify(List<Photo> photos) {
        for (var p : photos.stream().sorted(Comparator.comparing(Photo::fileId)).toList()) {
            if (!mobile.temporary(p.fileId(), p.sha256()))
                throw new BizException(InspectionErrors.PHOTO);
        }
    }

    void bind(ExecutionStore.Action a) {
        if (a.input().photos().isEmpty()) return;
        TransactionSynchronizationManager.registerSynchronization(
                new Binding(a.actor().userId(), a.actor().deviceId(), a.id()));
        for (var p : a.input().photos())
            if (!p.fileId().equals(files.getObject().bind(p.fileId(), docType(), a.id())))
                throw missing();
    }
}
