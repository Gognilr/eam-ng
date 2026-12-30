package com.plant.eam.project.app;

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
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ChangeSummary implements com.plant.eam.lifecycle.spi.DocSummaryProvider {
    private final ProjectStore store;
    private final JdbcTemplate db;

    public ChangeSummary(ProjectStore store, JdbcTemplate db) {
        this.store = store;
        this.db = db;
    }

    public String docType() {
        return "PRJ_CHANGE";
    }

    public DocSummary summary(UUID id) {
        var f =
                store.get(
                        db.queryForObject(
                                "select project_id from project.change_order where id=?",
                                UUID.class,
                                id),
                        false);
        var v =
                f.changes.stream()
                        .filter(c -> c.id().equals(id))
                        .findFirst()
                        .orElseThrow(ProjectStore::hidden);
        return new DocSummary(
                v.no(), v.kind(), v.status(), null, null, "/project/projects/" + f.id);
    }

    public ApprovalCard approvalCard(UUID id) {
        var f =
                store.get(
                        db.queryForObject(
                                "select project_id from project.change_order where id=?",
                                UUID.class,
                                id),
                        false);
        var v =
                f.changes.stream()
                        .filter(c -> c.id().equals(id))
                        .findFirst()
                        .orElseThrow(ProjectStore::hidden);
        var fields = new ArrayList<ApprovalField>();
        fields.add(new ApprovalField("编号", v.no()));
        fields.add(new ApprovalField("名称", f.title));
        fields.add(new ApprovalField("说明", v.note()));
        fields.add(new ApprovalField("费用变化", v.amount().toPlainString()));
        if (v.signature() != null) fields.add(new ApprovalField("签认", v.signature().toString()));
        return new ApprovalCard(fields, List.of());
    }
}
