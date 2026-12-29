package com.plant.eam.project.app;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.config.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.approval.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason="按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProjectSummary implements com.plant.eam.lifecycle.spi.DocSummaryProvider,com.plant.eam.lifecycle.spi.DocLinkPermissionProvider {
    private final ProjectStore store;
    private final JdbcTemplate db;

    public ProjectSummary(ProjectStore store,JdbcTemplate db){
        this.store=store;
        this.db=db;
    }

    public String docType(){return "PROJECT";}
    public DocSummary summary(UUID id){
        var f=store.get(id,false);
        return new DocSummary(f.number,f.title,f.status,null,null,"/project/projects/"+id);
    }
    public ApprovalCard approvalCard(UUID id){
        var f=store.get(id,false);
        var fields=new ArrayList<ApprovalField>();
        fields.add(new ApprovalField("编号",f.number));
        fields.add(new ApprovalField("名称",f.title));
        fields.add(new ApprovalField("必要性",f.necessity));
        fields.add(new ApprovalField("估算",Objects.toString(f.estimate,"待填")));
        if(f.design!=null)fields.add(new ApprovalField("方案",f.design));
        if(f.budget!=null)fields.add(new ApprovalField("预算",f.budget.toPlainString()));
        return new ApprovalCard(fields,List.of());
    }
    public String permissionCode(DocRef from){
        var f=store.get(from.docId(),true);
        return "WO".equals(f.sourceType)&&f.version==0&&f.applicant.equals(store.actor().id())?"project:project:apply":null;
    }
    @org.springframework.context.event.EventListener
    @Transactional(propagation=Propagation.MANDATORY)
    public void linked(DocLinked e){
        if(!"PROJECT".equals(e.fromType()))return;
        var f=store.get(e.fromId(),true);
        if(e.linkType()!=LinkType.SOURCE||!"WO".equals(e.toType())||!e.toId().equals(f.sourceId)
            ||!"WO".equals(f.sourceType)||f.version!=0)throw ProjectStore.denied();
    }
}
