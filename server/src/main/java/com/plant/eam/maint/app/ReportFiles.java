package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import com.plant.eam.maint.api.WorkOrderApi;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

/** 同时覆盖附件按文件号读取。来源巡检照片不在工单上建立第二个引用。 */
@Component
class ReportFiles implements BusinessFileOwnerProvider {
    private final ObjectProvider<WorkOrderApi> views;
    private final ObjectProvider<WorkOrderService> orders;
    private final ObjectProvider<FileBusinessReferenceApi> files;

    ReportFiles(
            ObjectProvider<WorkOrderApi> views,
            ObjectProvider<WorkOrderService> orders,
            ObjectProvider<FileBusinessReferenceApi> files) {
        this.views = views;
        this.orders = orders;
        this.files = files;
    }

    public String docType() {
        return "WO";
    }

    public boolean canRead(UUID actor, UUID order) {
        if (actor == null || order == null) return false;
        try {
            return actor.equals(orders.getObject().principal().userId())
                    && views.getObject().visible(order).isPresent()
                    && actor.equals(orders.getObject().principal().userId());
        } catch (BizException revoked) {
            return false;
        }
    }

    private record DraftBinding(UUID actor, UUID order) implements TransactionSynchronization {}

    private record CompletionBinding(UUID actor, UUID order)
            implements TransactionSynchronization {}

    void bindCompletion(UUID actor, UUID order, UUID photo) {
        TransactionSynchronizationManager.registerSynchronization(
                new CompletionBinding(actor, order));
        if (!photo.equals(files.getObject().bind(photo, "WO", order))) throw absent();
    }

    public UUID requireWrite(UUID actor, UUID order) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                && TransactionSynchronizationManager.getSynchronizations()
                        .contains(new CompletionBinding(actor, order))) {
            if (!canRead(actor, order)
                    || !orders.getObject()
                            .get(order)
                            .availableActions()
                            .contains("record-completion")) throw absent();
            return actor;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !TransactionSynchronizationManager.getSynchronizations()
                        .contains(new DraftBinding(actor, order))
                || !canRead(actor, order)) throw absent();
        var w = orders.getObject().load(order, true);
        if (!"DRAFT".equals(w.status())
                || w.version() != 0
                || !actor.equals(w.applicant())
                || !"REPORT".equals(w.source())
                || !orders.getObject().get(order).availableActions().contains("describe"))
            throw absent();
        return actor;
    }

    void bind(UUID actor, UUID order, UUID photo) {
        TransactionSynchronizationManager.registerSynchronization(new DraftBinding(actor, order));
        if (!photo.equals(files.getObject().bind(photo, "WO", order))) throw absent();
    }
}
