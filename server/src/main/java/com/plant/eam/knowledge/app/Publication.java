package com.plant.eam.knowledge.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.search.api.SearchIndexApi;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "仅消费真实审批证明和本模块到期任务，不以后台身份返回业务内容")
public class Publication {
    private final JdbcTemplate db;
    private final ApprovalCompletionProofApi proofs;
    private final LibraryIndex index;
    private final SearchIndexApi search;
    private final LibraryAccess access;
    private final AuditApi audit;

    public Publication(
            JdbcTemplate db,
            ApprovalCompletionProofApi proofs,
            LibraryIndex index,
            SearchIndexApi search,
            LibraryAccess access,
            AuditApi audit) {
        this.db = db;
        this.proofs = proofs;
        this.index = index;
        this.search = search;
        this.access = access;
        this.audit = audit;
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'KB_DOC' and #p0.gateCode() == 'APPROVAL'")
    public void completed(ApprovalCompleted event) {
        if (!"KB_DOC".equals(event.docType())
                || !"APPROVAL".equals(event.gateCode())
                || event.result() == null) return;
        UUID id = event.docId();
        var pending =
                db.queryForList(
                        """
            select v.status from knowledge.document_version v join knowledge.review a on a.document_id=v.id
            where v.id=? and a.instance_id=? and v.version=a.submitted_version and a.result is null
            and v.status in ('PENDING_APPROVAL','ABOLISH_PENDING') for update of v,a
            """,
                        String.class,
                        id,
                        event.instanceId());
        if (pending.isEmpty()) return;
        var proof = proofs.prove(event).orElseThrow(LibraryAccess::conflict);
        proof.verify();
        boolean publish = pending.getFirst().equals("PENDING_APPROVAL");
        boolean approved = event.result() == ApprovalResult.APPROVED;
        String status =
                publish
                        ? (approved ? "SCHEDULED" : "DRAFT")
                        : (approved ? "ABOLISHED" : "PUBLISHED");
        db.update(
                "update knowledge.review set result=?,completion_id=?,updated_at=?,version=version+1 where instance_id=?",
                event.result().name(),
                proof.completionId(),
                access.now(),
                event.instanceId());
        db.update(
                "update knowledge.document_version set status=?,updated_at=?,version=version+1 where id=?",
                status,
                access.now(),
                id);
        if (publish && approved) activate(id);
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "knowledge.doc.approval",
                        "knowledge",
                        "KB_DOC",
                        id,
                        null,
                        null,
                        "处理受控资料审批回执",
                        Map.of("instanceId", event.instanceId(), "result", status)));
        proof.verify();
    }

    void activate(UUID id) {
        var rows =
                db.queryForList(
                        """
            select number from knowledge.document_version where id=? and status='SCHEDULED' and effective<=? for update
            """,
                        String.class,
                        id,
                        access.today());
        if (rows.isEmpty()) return;
        db.update(
                """
            update knowledge.document_version set status='SUPERSEDED',version=version+1,updated_at=?
            where number=? and status='PUBLISHED'
            """,
                access.now(),
                rows.getFirst());
        db.update(
                """
            update knowledge.document_version set status='PUBLISHED',version=version+1,updated_at=?,
            review_due=greatest(effective,?::date)+review_days where id=?
            """,
                access.now(),
                access.today(),
                id);
        search.upsert(index.load(Set.of(id)).getFirst());
    }

    @org.springframework.scheduling.annotation.Scheduled(
            cron = "0 0 0 * * *",
            zone = "Asia/Shanghai")
    public void due() {
        db.queryForList(
                        "select id from knowledge.document_version where status='SCHEDULED' and effective<=?",
                        UUID.class,
                        access.today())
                .forEach(this::activate);
        db.query(
                """
            select id,created_by,review_due from knowledge.document_version where status='PUBLISHED' and review_due<=?
            """,
                r -> {
                    var id = r.getObject(1, UUID.class);
                    if (db.update(
                                    "insert into knowledge.reminder(topic,subject,due) values('REVIEW',?,?) on conflict do nothing",
                                    id,
                                    r.getObject(3, LocalDate.class))
                            == 1)
                        access.message(r.getObject(2, UUID.class), "doc.review-due", "资料待复审", id);
                },
                access.today().plusDays(1));
    }
}
