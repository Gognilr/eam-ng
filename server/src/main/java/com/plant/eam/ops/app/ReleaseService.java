package com.plant.eam.ops.app;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.ops.api.ReleaseView;
import com.plant.eam.ops.domain.OpsErrors;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReleaseService {
    private static final int PAGE_LIMIT = 500; // hardcode-ok: 版本列表资源上限
    private final JdbcTemplate jdbc;
    private final Ids ids;
    private final Clock clock;
    private final PermissionApi permissions;

    public ReleaseService(JdbcTemplate jdbc, Ids ids, Clock clock, PermissionApi permissions) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.clock = clock;
        this.permissions = permissions;
    }

    @Transactional
    public void record(String releaseVersion, Instant buildTime, String gitCommit) {
        if (releaseVersion == null || releaseVersion.isBlank()) return;
        if (!releaseVersion.matches("[A-Za-z0-9_.+-]{1,20}")
                || (gitCommit != null && !gitCommit.matches("[0-9a-fA-F]{7,40}")))
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        jdbc.queryForObject(
                "select pg_advisory_xact_lock(hashtextextended('ops.release',0))", Object.class);
        var previous =
                jdbc.query(
                        "select release_version from sys.ops_release order by release_order desc limit 1",
                        (rs, row) -> rs.getString(1));
        if (!previous.isEmpty() && previous.getFirst().equals(releaseVersion)) return;
        jdbc.update(
                "insert into sys.ops_release(id,created_at,release_version,build_time,git_commit,first_started_at,previous_version)values(?,?,?,?,?,?,?)",
                ids.newId(),
                OffsetDateTime.now(clock),
                releaseVersion,
                buildTime == null ? null : buildTime.atOffset(ZoneOffset.UTC),
                gitCommit,
                OffsetDateTime.now(clock),
                previous.isEmpty() ? null : previous.getFirst());
    }

    @Transactional(readOnly = true)
    public List<ReleaseView> list(int limit) {
        UUID actor = requireReader();
        if (limit < 1 || limit > PAGE_LIMIT)
            throw new BizException(OpsErrors.INVALID_CONFIGURATION); // hardcode-ok: 版本列表资源上限
        var result =
                jdbc.query(
                        "select * from sys.ops_release order by release_order desc limit ?",
                        (rs, row) ->
                                new ReleaseView(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("release_version"),
                                        rs.getObject("build_time", OffsetDateTime.class),
                                        rs.getString("git_commit"),
                                        rs.getObject("first_started_at", OffsetDateTime.class),
                                        rs.getString("previous_version")),
                        limit);
        if (!actor.equals(requireReader())) throw new BizException(OpsErrors.PERMISSION_DENIED);
        return result;
    }

    private UUID requireReader() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal actor)
                || !permissions.has(actor.userId(), "ops:health:view"))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        return actor.userId();
    }
}
