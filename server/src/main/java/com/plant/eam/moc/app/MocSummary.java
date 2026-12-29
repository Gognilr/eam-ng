package com.plant.eam.moc.app;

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
public class MocSummary implements com.plant.eam.lifecycle.spi.DocSummaryProvider {
    private final MocStore store;
    private final JdbcTemplate db;

    public MocSummary(MocStore store,JdbcTemplate db){
        this.store=store;
        this.db=db;
    }

    public String docType(){return "MOC";}
    public DocSummary summary(UUID id){
        var f=store.get(id,false);
        return new DocSummary(f.number,f.title,f.status,null,null,"/moc/mocs/"+id);
    }
    public ApprovalCard approvalCard(UUID id){
        var f=store.get(id,false);
        var fields=new ArrayList<ApprovalField>();
        fields.add(new ApprovalField("编号",f.number));
        fields.add(new ApprovalField("名称",f.title));
        fields.add(new ApprovalField("内容",f.content));
        fields.add(new ApprovalField("原因",f.reason));
        fields.add(new ApprovalField("分级与评估",f.level+" · "+f.method));
        fields.add(new ApprovalField("结论",Objects.toString(f.conclusion,"待评估")));
        for(var r:f.risks)fields.add(new ApprovalField(r.hazard(),r.measure()));
        if(f.extension!=null)fields.add(new ApprovalField("延期至",f.extension.toString()));
        return new ApprovalCard(fields,List.of());
    }
}
