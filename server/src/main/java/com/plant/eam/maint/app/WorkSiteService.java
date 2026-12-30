package com.plant.eam.maint.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.*;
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
public class WorkSiteService implements WorkSiteApi {
    private final JdbcTemplate db;
    private final DataScopeChecker scope;
    private final PermissionApi rights;
    private final ObjectMapper json;

    public WorkSiteService(
            JdbcTemplate db, DataScopeChecker scope, PermissionApi rights, ObjectMapper json) {
        this.db = db;
        this.scope = scope;
        this.rights = rights;
        this.json = json;
    }

    public WorkSite lock(UUID id) {
        var auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext()
                        .getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal u)
                || !rights.has(u.userId(), "maint:wo:view"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        scope.requireRead("WO", id);
        return db
                .query(
                        """
            select w.*,m.original,
            (select max(acted_at) from maint.wo_action where wo_id=w.id and action in ('suspend','accept-fail')) interrupted,
            (select max(acted_at) from maint.wo_action where wo_id=w.id and action='accept-fail') rework
            from maint.work_order w left join maint.wo_maintenance m on m.wo_id=w.id where w.id=? for share of w
            """,
                        (r, n) -> {
                            var asset = r.getObject("equipment_id", UUID.class);
                            var place = r.getObject("location_id", UUID.class);
                            scope.requireRead("EQUIPMENT", asset);
                            scope.requireRead("ASSET_LOCATION", place);
                            var required = new HashSet<String>();
                            if (r.getString("original") != null) {
                                for (var task :
                                        json.readValue(
                                                        r.getString("original"),
                                                        MaintenanceOrderApi.Order.class)
                                                .tasks()) required.addAll(task.permits());
                            }
                            var paused = r.getTimestamp("interrupted");
                            var rework = r.getTimestamp("rework");
                            return new WorkSite(
                                    id,
                                    asset,
                                    place,
                                    r.getObject("installation_id", UUID.class),
                                    r.getObject("owner_org_id", UUID.class),
                                    r.getInt("version"),
                                    r.getString("status"),
                                    r.getObject("executor_id", UUID.class),
                                    Set.copyOf(required),
                                    paused == null ? null : paused.toInstant(),
                                    rework == null ? null : rework.toInstant());
                        },
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
    }
}
