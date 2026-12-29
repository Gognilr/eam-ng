package com.plant.eam.permit.app;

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
import com.plant.eam.permit.api.PermitModel.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.EnergyApi.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.feature.api.*;
import static com.plant.eam.permit.domain.PermitRules.*;
import static com.plant.eam.permit.domain.PermitHistory.*;
import static com.plant.eam.permit.app.PermitStore.*;
import com.plant.eam.maint.api.WorkSiteApi.WorkSite;
import java.util.stream.Collectors;

@Service
@Transactional
@NoDataScope(reason="按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class PermitPrint implements com.plant.eam.print.spi.PrintDataProvider {
    private final PermitDesk desk;
    private final PermitStore s;

    public PermitPrint(PermitDesk desk,PermitStore s){
        this.desk=desk;
        this.s=s;
    }

    public String docType(){return "PERMIT";}
    public JsonNode model(UUID id){
        var view=desk.detail(id);
        return s.tree(Map.of("ticket",view.file(),"links",view.links(),"asOf",view.asOf(),
            "warnings",view.warnings(),"scan",view.scan()));
    }
}
