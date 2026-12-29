package com.plant.eam.specialty.app;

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
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.spi.*;
import com.plant.eam.specialty.domain.ProfessionalRules;
import static com.plant.eam.specialty.domain.ProfessionalRules.*;
import static com.plant.eam.specialty.app.ComplianceStore.*;

@Service
@Transactional
@NoDataScope(reason="按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class RelaySummary implements com.plant.eam.lifecycle.spi.DocSummaryProvider {
    private final ProfessionalStore s;

    public RelaySummary(ProfessionalStore s){
        this.s=s;
    }

    public String docType(){return "RELAY_SETTING";}
    private SpecFile relay(UUID id){
        var f=s.get(id,false);
        if(!"RELAY".equals(f.plan.kind))throw missing();
        return f;
    }
    public DocSummary summary(UUID id){
        var f=relay(id);
        return new DocSummary(f.number,"继保定值 "+f.plan.code,f.status,null,null,"/specialty/records/"+id);
    }
    public ApprovalCard approvalCard(UUID id){
        var f=relay(id);
        return new ApprovalCard(List.of(new ApprovalField("设备",f.equipmentCode),
            new ApprovalField("定值单",f.number),new ApprovalField("原定值",Objects.toString(f.setting,"首次下达")),
            new ApprovalField("新定值",f.proposed),new ApprovalField("变更依据",f.reason)),List.of());
    }
}
