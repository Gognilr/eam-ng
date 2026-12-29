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
public class ProjectInspectionSource implements com.plant.eam.specialty.spi.NdtProjectSource {
    private final ObjectProvider<com.plant.eam.project.api.ProjectOriginalApi> projects;

    public ProjectInspectionSource(ObjectProvider<com.plant.eam.project.api.ProjectOriginalApi> projects){
        this.projects=projects;
    }

    public boolean includes(UUID id,int version,UUID equipment){
        var f=projects.getObject().original(id,version).file();
        return equipment.equals(f.equipment)||f.items.stream().anyMatch(item->equipment.equals(item.equipment()));
    }
}
