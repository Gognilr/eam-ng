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
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.moc.api.MocApi;
import com.plant.eam.moc.api.MocApi.CreateMocCmd;
import com.plant.eam.maint.api.ProjectExecutionApi;
import com.plant.eam.pm.api.*;
import com.plant.eam.contractor.api.ProjectAdmissionApi;
import com.plant.eam.lifecycle.spi.ProjectTransfer;
import com.plant.eam.lifecycle.spi.ProjectTransfer.*;
import static com.plant.eam.project.app.ProjectStore.*;
import static com.plant.eam.project.domain.ProjectRules.*;

@Service
@Transactional
@NoDataScope(reason="按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class WorkLink implements com.plant.eam.moc.spi.ImplementationSource {
    private final ProjectExecutionApi work;
    private final ProjectStore s;
    private final ObjectProvider<MocApi> changes;
    private final JdbcTemplate db;

    public WorkLink(ProjectExecutionApi work,ProjectStore s,ObjectProvider<MocApi> changes,JdbcTemplate db){
        this.work=work;
        this.s=s;
        this.changes=changes;
        this.db=db;
    }

    public String type(){return "WO";}
    public Evidence lock(UUID id,boolean forLink){
        if(forLink){
            var row=work.read(id);
            expect(!Set.of("CANCELLED","CLOSED","CONVERTED","REJECTED","VOIDED").contains(row.state()));
            return new Evidence(row.equipment(),row.location(),null);
        }
        var p=work.proof(id);
        return p==null?new Evidence(null,null,null):new Evidence(p.equipment(),null,p.at());
    }
    @org.springframework.context.event.EventListener
    @Transactional(propagation=Propagation.MANDATORY)
    public void onClose(com.plant.eam.maint.api.WorkOrderClosed e){
        if(work.proof(e.workOrderId())!=null)changes.getObject().completed(type(),e.workOrderId());
    }
}
