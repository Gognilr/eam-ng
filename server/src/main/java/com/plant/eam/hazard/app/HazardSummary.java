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
@NoDataScope(reason="只读当前主体可见的目标原件，SOURCE 对照隐患持有的原始异常")
class HazardSummary implements DocSummaryProvider {
    private final ObjectProvider<HazardAccess> access;
    HazardSummary(ObjectProvider<HazardAccess> access) { this.access=access; }
    public String docType() { return DOC; }

    @Transactional(readOnly=true)
    public DocSummary summary(UUID id) {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if (auth==null || !(auth.getPrincipal() instanceof UserPrincipal p)) throw denied();
        var a=access.getObject();
        if (!a.visible(a.actor(p.deviceId()!=null),id)) throw missing();
        var route=a.has(p,VIEW) ? "/hazard/hazards/"+id : "/hazard/my-reports";
        return a.db.query("select doc_no,status from hazard.hazard where id=?",
                (r,n)->new DocSummary(r.getString(1),"隐患初报",r.getString(2),null,null,route),id)
                .stream().findFirst().orElseThrow(HazardAccess::missing);
    }

    @Transactional(readOnly=true)
    public ApprovalCard approvalCard(UUID id) {
        return new ApprovalCard(List.of(new ApprovalField("隐患编号",summary(id).docNo())),List.of());
    }

    @EventListener
    @Transactional(propagation=Propagation.MANDATORY)
    public void linked(DocLinked event) {
        if (event.linkType()!=LinkType.SOURCE || !"INSP_ANOMALY".equals(event.fromType()) || !DOC.equals(event.toType())) return;
        if (access.getObject().db.queryForList("""
                select id from hazard.hazard where id=? and anomaly_id=? and doc_no=?
                and source_branch is not null and occurrence_id is not null for share
                """,UUID.class,event.toId(),event.fromId(),event.toNo()).isEmpty()) throw missing();
    }
}
