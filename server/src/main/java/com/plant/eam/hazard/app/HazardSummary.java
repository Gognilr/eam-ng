package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.app.HazardAccess.*;

import com.plant.eam.common.security.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.DocSummaryProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
@NoDataScope(reason = "只读当前主体可见的目标原件，SOURCE 对照隐患持有的原始异常")
class HazardSummary
        implements DocSummaryProvider, com.plant.eam.lifecycle.spi.DocLinkPermissionProvider {
    private final ObjectProvider<HazardAccess> access;

    HazardSummary(ObjectProvider<HazardAccess> access) {
        this.access = access;
    }

    public String docType() {
        return DOC;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<DocLinkApi> links;

    record Transfer(UUID user, UUID hazard, String type, UUID target)
            implements org.springframework.transaction.support.TransactionSynchronization {}

    private Optional<Transfer> transfer(UUID id) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) return Optional.empty();
        return org
                .springframework
                .transaction
                .support
                .TransactionSynchronizationManager
                .getSynchronizations()
                .stream()
                .filter(Transfer.class::isInstance)
                .map(Transfer.class::cast)
                .filter(
                        t ->
                                t.hazard().equals(id)
                                        && t.user()
                                                .equals(access.getObject().actor(false).userId()))
                .findFirst();
    }

    public String permissionCode(DocRef from) {
        return DOC.equals(from.docType()) && transfer(from.docId()).isPresent() ? VIEW : null;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void linkTarget(UUID actor, UUID hazard, String type, UUID id) {
        org.springframework.transaction.support.TransactionSynchronizationManager
                .registerSynchronization(new Transfer(actor, hazard, type, id));
        links.getObject()
                .link(new DocRef(DOC, hazard, null), new DocRef(type, id, null), LinkType.SOURCE);
    }

    @Transactional(readOnly = true)
    public DocSummary summary(UUID id) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserPrincipal p)) throw denied();
        var a = access.getObject();
        if (!a.visible(a.actor(p.deviceId() != null), id)) throw missing();
        var route = a.has(p, VIEW) ? "/hazard/hazards/" + id : "/hazard/my-reports";
        return a
                .db
                .query(
                        "select doc_no,status from hazard.hazard where id=?",
                        (r, n) ->
                                new DocSummary(
                                        r.getString(1), "隐患治理", r.getString(2), null, null, route),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(HazardAccess::missing);
    }

    @Transactional(readOnly = true)
    public ApprovalCard approvalCard(UUID id) {
        var fields = new ArrayList<ApprovalField>();
        fields.add(new ApprovalField("隐患编号", summary(id).docNo()));
        access.getObject()
                .db
                .query(
                        """
            select description,measures,due_at,supervised from hazard.hazard where id=?
            """,
                        q -> {
                            fields.add(new ApprovalField("问题", q.getString(1)));
                            if (q.getString(2) != null)
                                fields.add(new ApprovalField("整改措施", q.getString(2)));
                            if (q.getString(3) != null)
                                fields.add(new ApprovalField("期限", q.getString(3)));
                        },
                        id);
        access.getObject()
                .db
                .query(
                        """
            select g.evidence->'plan'->'commitments' from hazard.governance_log g join hazard.hazard h on h.id=g.hazard_id
            where h.id=? and g.doc_version=h.approval_version
            """,
                        q -> {
                            fields.add(new ApprovalField("五落实", q.getString(1)));
                        },
                        id);
        return new ApprovalCard(fields, List.of());
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void linked(DocLinked event) {
        if (DOC.equals(event.fromType())) {
            var target = transfer(event.fromId()).orElseThrow(HazardAccess::denied);
            if (event.linkType() != LinkType.SOURCE
                    || !target.target().equals(event.toId())
                    || !target.type().equals(event.toType())) throw denied();
            return;
        }
        if (event.linkType() != LinkType.SOURCE
                || !"INSP_ANOMALY".equals(event.fromType())
                || !DOC.equals(event.toType())) return;
        if (access.getObject()
                .db
                .queryForList(
                        """
                select id from hazard.hazard where id=? and anomaly_id=? and doc_no=?
                and source_branch is not null and occurrence_id is not null for share
                """,
                        UUID.class,
                        event.toId(),
                        event.fromId(),
                        event.toNo())
                .isEmpty()) throw missing();
    }
}
