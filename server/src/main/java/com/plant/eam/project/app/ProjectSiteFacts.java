package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.project.api.Turnaround.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProjectSiteFacts implements com.plant.eam.specialty.spi.ProjectSiteSource {
    private final ProjectStore store;
    private final TurnaroundRecords records;

    public ProjectSiteFacts(ProjectStore store, TurnaroundRecords records) {
        this.store = store;
        this.records = records;
    }

    public boolean available(
            UUID project, UUID order, UUID location, UUID blind, String action, boolean completed) {
        var f = store.get(project, false);
        if (!store.has("project:view") || !Set.of("EXECUTE", "MID_ACCEPT").contains(f.status))
            return false;
        var d = records.visible(f);
        if (d.tasks.stream().noneMatch(v -> order.equals(v.order()))
                && f.items.stream().noneMatch(i -> order.equals(i.order()))) return false;
        if (blind == null) return true;
        return store.has("blind:manage")
                && d.blinds.stream()
                        .anyMatch(
                                b ->
                                        b.id.equals(blind)
                                                && location.equals(b.spec.location())
                                                && ("INSERT".equals(action)
                                                                ? (completed
                                                                        ? "INSTALLED"
                                                                        : "WAIT_INSTALL")
                                                                : (completed
                                                                        ? "REMOVED"
                                                                        : "WAIT_REMOVE"))
                                                        .equals(b.state));
    }
}
