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
public class ChangeScope implements DocScopeApi {
    private final JdbcTemplate db;

    public ChangeScope(JdbcTemplate db) {
        this.db = db;
    }

    public String docType() {
        return "PRJ_CHANGE";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        "select owner_org_id,specialty_code,domain_code from project.change_order where id=?",
                        (r, n) ->
                                new DocumentScope(
                                        Set.of(r.getObject(1, UUID.class)),
                                        r.getString(2),
                                        r.getString(3),
                                        true,
                                        r.getString(2) != null,
                                        r.getString(3) != null),
                        id)
                .stream()
                .findFirst();
    }
}
