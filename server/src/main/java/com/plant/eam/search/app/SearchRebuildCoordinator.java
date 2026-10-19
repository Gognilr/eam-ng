package com.plant.eam.search.app;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.MaintenanceGate;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.search.api.SearchRebuildView;
import com.plant.eam.search.domain.SearchErrors;
import java.time.*;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

@Service
public class SearchRebuildCoordinator {
    private final SearchService search;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final Ids ids;
    private final Clock clock;
    private final AsyncTaskExecutor executor;
    private final MaintenanceGate maintenanceGate;

    public SearchRebuildCoordinator(
            SearchService search,
            JdbcTemplate jdbc,
            PermissionApi permissions,
            Ids ids,
            Clock clock,
            @Qualifier("applicationTaskExecutor") AsyncTaskExecutor executor,
            MaintenanceGate maintenanceGate) {
        this.search = search;
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.ids = ids;
        this.clock = clock;
        this.executor = executor;
        this.maintenanceGate = maintenanceGate;
    }

    public SearchRebuildView create() {
        UUID actor = require();
        var admission = maintenanceGate.tryAcquireWrite();
        if (admission == null) throw new BizException(SearchErrors.MAINTENANCE_LOCKED);
        boolean submitted = false;
        try {
            UUID id = ids.newId();
            jdbc.update(
                    "insert into sys.srch_rebuild_job(id,created_at,created_by,status) values(?,?,?,'RUNNING')",
                    id,
                    OffsetDateTime.now(clock),
                    actor);
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(SecurityContextHolder.getContext().getAuthentication());
            try {
                executor.execute(
                        new DelegatingSecurityContextRunnable(
                                () -> {
                                    try {
                                        int count = search.rebuildNow();
                                        jdbc.update(
                                                "update sys.srch_rebuild_job set status='DONE',indexed_count=?,finished_at=?,updated_at=?,updated_by=?,version=version+1 where id=? and status='RUNNING'",
                                                count,
                                                OffsetDateTime.now(clock),
                                                OffsetDateTime.now(clock),
                                                actor,
                                                id);
                                    } catch (RuntimeException ex) {
                                        fail(id, actor);
                                    } finally {
                                        admission.close();
                                    }
                                },
                                context));
                submitted = true;
            } catch (RuntimeException ex) {
                fail(id, actor);
            }
            return job(id);
        } finally {
            if (!submitted) admission.close();
        }
    }

    public SearchRebuildView job(UUID id) {
        require();
        var rows =
                jdbc.query(
                        "select id,status,indexed_count,created_at,finished_at from sys.srch_rebuild_job where id=?",
                        (rs, row) ->
                                new SearchRebuildView(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("status"),
                                        rs.getObject("indexed_count", Integer.class),
                                        rs.getObject("created_at", OffsetDateTime.class),
                                        rs.getObject("finished_at", OffsetDateTime.class)),
                        id);
        if (rows.size() != 1) throw new BizException(SearchErrors.SOURCE_UNAVAILABLE);
        return rows.getFirst();
    }

    private void fail(UUID id, UUID actor) {
        jdbc.update(
                "update sys.srch_rebuild_job set status='FAILED',finished_at=?,updated_at=?,updated_by=?,version=version+1 where id=? and status='RUNNING'",
                OffsetDateTime.now(clock),
                OffsetDateTime.now(clock),
                actor,
                id);
    }

    private UUID require() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p))
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (!permissions.has(p.userId(), "sys:search:admin"))
            throw new BizException(SearchErrors.PERMISSION_DENIED);
        return p.userId();
    }
}
