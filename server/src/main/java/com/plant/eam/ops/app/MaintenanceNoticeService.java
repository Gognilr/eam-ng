package com.plant.eam.ops.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.MaintenanceGate;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ConfigParameterView;
import com.plant.eam.config.api.MinimumAppVersionApi;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.ops.api.CurrentMaintenanceNoticeResponse;
import com.plant.eam.ops.api.MaintenanceNoticeActionRequest;
import com.plant.eam.ops.api.MaintenanceNoticeCreateRequest;
import com.plant.eam.ops.api.MaintenanceNoticeCreateResponse;
import com.plant.eam.ops.api.MaintenanceNoticeView;
import com.plant.eam.ops.api.MinimumAppVersionRequest;
import com.plant.eam.ops.domain.OpsErrors;
import com.plant.eam.schedule.api.ScheduleOperationsApi;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class MaintenanceNoticeService {

    private static final String NOTICE_WAIT_PARAM = "ops.maintenance.notice-wait-minutes";
    private static final String NOTICE_LOCK_KEY = "ops.maintenance.notice";
    private static final RowMapper<NoticeRow> NOTICE_MAPPER = MaintenanceNoticeService::mapNotice;

    private final PermissionApi permissions;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ParamApi parameters;
    private final MinimumAppVersionApi minimumAppVersion;
    private final AuditApi audit;
    private final ScheduleOperationsApi schedule;
    private final MaintenanceGate gate;
    private final Clock clock;
    private final Ids ids;
    private final ReentrantLock transitionLock = new ReentrantLock(true);

    public MaintenanceNoticeService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            PlatformTransactionManager transactionManager,
            ParamApi parameters,
            MinimumAppVersionApi minimumAppVersion,
            AuditApi audit,
            ScheduleOperationsApi schedule,
            MaintenanceGate gate,
            Clock clock,
            Ids ids) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.transactions = new TransactionTemplate(transactionManager);
        this.parameters = parameters;
        this.minimumAppVersion = minimumAppVersion;
        this.audit = audit;
        this.schedule = schedule;
        this.gate = gate;
        this.clock = clock;
        this.ids = ids;
    }

    public MaintenanceNoticeCreateResponse publish(MaintenanceNoticeCreateRequest request) {
        UserPrincipal actor = actor();
        int waitMinutes = noticeWaitMinutes();
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (request.plannedStartAt().isBefore(now)
                || (request.expectedEndAt() != null
                        && !request.expectedEndAt().isAfter(request.plannedStartAt()))) {
            throw new BizException(OpsErrors.STATE_CONFLICT);
        }
        UUID id = ids.newId();
        try {
            NoticeRow notice =
                    transactions.execute(
                            transaction -> {
                                jdbc.queryForObject(
                                        "select pg_advisory_xact_lock(hashtextextended(?,0))",
                                        Object.class,
                                        NOTICE_LOCK_KEY);
                                if (hasActiveNotice()) {
                                    throw new BizException(OpsErrors.STATE_CONFLICT);
                                }
                                jdbc.update(
                                        "insert into sys.ops_maintenance_notice(id,created_at,created_by,version,title,planned_start_at,expected_end_at,expected_impact,security_note,notice_wait_minutes,status) values(?,?,?,?,?,?,?,?,?,?, 'ACTIVE')",
                                        id,
                                        now,
                                        actor.userId(),
                                        0,
                                        request.title().strip(),
                                        request.plannedStartAt(),
                                        request.expectedEndAt(),
                                        request.expectedImpact().strip(),
                                        request.securityNote().strip(),
                                        waitMinutes);
                                audit("ops.maintenance.publish", actor, id, 0, "已发布维护公告");
                                return findById(id, false);
                            });
            return new MaintenanceNoticeCreateResponse(view(notice), now, waitMinutes);
        } catch (DuplicateKeyException exception) {
            throw new BizException(OpsErrors.STATE_CONFLICT);
        }
    }

    public CurrentMaintenanceNoticeResponse current() {
        List<NoticeRow> active =
                jdbc.query(
                        "select id,created_at,title,planned_start_at,expected_end_at,expected_impact,security_note,notice_wait_minutes,status,started_at,ended_at,version from sys.ops_maintenance_notice where status='ACTIVE'",
                        NOTICE_MAPPER);
        if (active.size() > 1) throw new IllegalStateException("活动维护公告状态不一致");
        return new CurrentMaintenanceNoticeResponse(
                active.isEmpty() ? null : view(active.getFirst()));
    }

    public MaintenanceNoticeView start(UUID id, MaintenanceNoticeActionRequest request) {
        transitionLock.lock();
        try {
            UserPrincipal operator = actor();
            NoticeRow checked =
                    transactions.execute(transaction -> checkedActiveNotice(id, request));
            ensureStartWindow(checked);
            if (!gate.beginDraining()) throw new BizException(OpsErrors.STATE_CONFLICT);
            boolean intentCommitted = false;
            try {
                NoticeRow started =
                        transactions.execute(
                                transaction -> {
                                    NoticeRow current = checkedActiveNotice(id, request);
                                    ensureStartWindow(current);
                                    OffsetDateTime startedAt = OffsetDateTime.now(clock);
                                    int updated =
                                            jdbc.update(
                                                    "update sys.ops_maintenance_notice set started_at=?,updated_at=?,updated_by=?,version=version+1 where id=? and status='ACTIVE' and started_at is null and version=?",
                                                    startedAt,
                                                    startedAt,
                                                    actor().userId(),
                                                    id,
                                                    request.version());
                                    if (updated != 1)
                                        throw new BizException(OpsErrors.STATE_CONFLICT);
                                    int nextVersion = request.version() + 1;
                                    audit(
                                            "ops.maintenance.start",
                                            actor(),
                                            id,
                                            nextVersion,
                                            "维护闸门开始排空");
                                    return findById(id, false);
                                });
                intentCommitted = true;
                schedule.pauseForMaintenance();
                gate.awaitQuiescent();
                if (!operator.userId().equals(actor().userId()))
                    throw new BizException(OpsErrors.PERMISSION_DENIED);
                gate.activate();
                return view(started);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("维护闸门排空被中断并保持封闭", exception);
            } catch (RuntimeException | Error exception) {
                if (!intentCommitted) reopenIfStartIntentWasNotCommitted(id);
                throw exception;
            }
        } finally {
            transitionLock.unlock();
        }
    }

    public MaintenanceNoticeView cancel(UUID id, MaintenanceNoticeActionRequest request) {
        transitionLock.lock();
        try {
            UserPrincipal actor = actor();
            NoticeRow cancelled =
                    transactions.execute(
                            transaction -> {
                                NoticeRow row = checkedActiveNotice(id, request);
                                if (row.startedAt() != null)
                                    throw new BizException(OpsErrors.STATE_CONFLICT);
                                OffsetDateTime endedAt = OffsetDateTime.now(clock);
                                int updated =
                                        jdbc.update(
                                                "update sys.ops_maintenance_notice set status='CANCELLED',ended_at=?,updated_at=?,updated_by=?,version=version+1 where id=? and status='ACTIVE' and started_at is null and version=?",
                                                endedAt,
                                                endedAt,
                                                actor.userId(),
                                                id,
                                                request.version());
                                if (updated != 1) throw new BizException(OpsErrors.STATE_CONFLICT);
                                audit(
                                        "ops.maintenance.cancel",
                                        actor,
                                        id,
                                        request.version() + 1,
                                        "已取消尚未開始的維護公告");
                                return findById(id, false);
                            });
            if (!gate.isOpen()) {
                schedule.resumeAfterMaintenance();
                gate.open();
            }
            return view(cancelled);
        } finally {
            transitionLock.unlock();
        }
    }

    public MaintenanceNoticeView complete(UUID id, MaintenanceNoticeActionRequest request) {
        transitionLock.lock();
        try {
            UserPrincipal operator = actor();
            transactions.execute(transaction -> checkedStartedNotice(id, request));
            if (gate.isOpen() && !gate.beginDraining())
                throw new BizException(OpsErrors.STATE_CONFLICT);
            // Q-406：开始排空中断可能保留DRAINING，完成时仍须等真实在途工作退出。
            schedule.pauseForMaintenance();
            try {
                gate.awaitQuiescent();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("维护闸门排空被中断并保持封闭", exception);
            }
            if (!operator.userId().equals(actor().userId()))
                throw new BizException(OpsErrors.PERMISSION_DENIED);
            gate.activate();

            try {
                // Q-409：恢复本身失败也必须尝试暂停，原始失败不能被补偿异常覆盖。
                schedule.resumeAfterMaintenance();
                NoticeRow completed =
                        transactions.execute(
                                transaction -> {
                                    NoticeRow row = checkedStartedNotice(id, request);
                                    OffsetDateTime endedAt = OffsetDateTime.now(clock);
                                    int updated =
                                            jdbc.update(
                                                    "update sys.ops_maintenance_notice set status='COMPLETED',ended_at=?,updated_at=?,updated_by=?,version=version+1 where id=? and status='ACTIVE' and started_at is not null and version=?",
                                                    endedAt,
                                                    endedAt,
                                                    actor().userId(),
                                                    id,
                                                    request.version());
                                    if (updated != 1)
                                        throw new BizException(OpsErrors.STATE_CONFLICT);
                                    audit(
                                            "ops.maintenance.complete",
                                            actor(),
                                            id,
                                            request.version() + 1,
                                            "升级或回滚验收完成，维护闸门解除");
                                    return findById(id, false);
                                });
                gate.open();
                return view(completed);
            } catch (RuntimeException | Error exception) {
                try {
                    schedule.pauseForMaintenance();
                } catch (RuntimeException | Error compensationFailure) {
                    if (compensationFailure != exception)
                        exception.addSuppressed(compensationFailure);
                }
                throw exception;
            }
        } finally {
            transitionLock.unlock();
        }
    }

    public ConfigParameterView raiseMinimumAppVersion(UUID id, MinimumAppVersionRequest request) {
        transitionLock.lock();
        try {
            return transactions.execute(
                    transaction -> {
                        UserPrincipal operator = actor("ops:maintenance:min-app-version");
                        NoticeRow row =
                                checkedStartedNotice(
                                        id, new MaintenanceNoticeActionRequest(request.version()));
                        if (gate.isOpen()) throw new BizException(OpsErrors.STATE_CONFLICT);
                        ConfigParameterView updated =
                                minimumAppVersion.raiseMinimumVersion(request.minimumAppVersion());
                        jdbc.update(
                                "update sys.ops_maintenance_notice set updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                                OffsetDateTime.now(clock),
                                operator.userId(),
                                id,
                                row.version());
                        audit(
                                "ops.maintenance.min-app-version",
                                operator,
                                id,
                                row.version() + 1,
                                "已更新最低 App 版本");
                        return updated;
                    });
        } finally {
            transitionLock.unlock();
        }
    }

    public String currentMinimumAppVersion() {
        actor("ops:maintenance:min-app-version");
        return parameters.requiredValue("sync.min-app-version");
    }

    private NoticeRow checkedActiveNotice(UUID id, MaintenanceNoticeActionRequest request) {
        NoticeRow row = findById(id, true);
        if (!"ACTIVE".equals(row.status()) || row.endedAt() != null)
            throw new BizException(OpsErrors.STATE_CONFLICT);
        checkVersion(row, request);
        return row;
    }

    private NoticeRow checkedStartedNotice(UUID id, MaintenanceNoticeActionRequest request) {
        NoticeRow row = checkedActiveNotice(id, request);
        if (row.startedAt() == null) throw new BizException(OpsErrors.STATE_CONFLICT);
        return row;
    }

    private NoticeRow findById(UUID id, boolean forUpdate) {
        // 规格：AGENTS红线3；固定查询与固定行锁查询，不拼接SQL。
        String sql =
                forUpdate
                        ? "select id,created_at,title,planned_start_at,expected_end_at,expected_impact,security_note,notice_wait_minutes,status,started_at,ended_at,version from sys.ops_maintenance_notice where id=? for update"
                        : "select id,created_at,title,planned_start_at,expected_end_at,expected_impact,security_note,notice_wait_minutes,status,started_at,ended_at,version from sys.ops_maintenance_notice where id=?";
        return jdbc.query(sql, NOTICE_MAPPER, id).stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OpsErrors.NOT_FOUND));
    }

    private boolean hasActiveNotice() {
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select exists(select 1 from sys.ops_maintenance_notice where status='ACTIVE')",
                        Boolean.class));
    }

    private int noticeWaitMinutes() {
        int value = parameters.requiredInteger(NOTICE_WAIT_PARAM);
        // hardcode-ok: Q-261/Q-416：1..120校验已批准参数范围，等待值由ParamApi读取。
        if (value < 1 || value > 120) throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        return value;
    }

    private void ensureStartWindow(NoticeRow row) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime earliest = row.createdAt().plus(Duration.ofMinutes(row.waitMinutes()));
        if (now.isBefore(earliest) || now.isBefore(row.plannedStartAt())) {
            throw new BizException(OpsErrors.STATE_CONFLICT);
        }
    }

    private void reopenIfStartIntentWasNotCommitted(UUID id) {
        try {
            boolean committed =
                    Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "select exists(select 1 from sys.ops_maintenance_notice where id=? and status='ACTIVE' and started_at is not null)",
                                    Boolean.class,
                                    id));
            if (!committed) gate.open();
        } catch (RuntimeException ignored) {
            // A failed state read is not evidence that it is safe to reopen the gate.
        }
    }

    private void checkVersion(NoticeRow row, MaintenanceNoticeActionRequest request) {
        if (request.version() == null || request.version() != row.version()) {
            throw new BizException(OpsErrors.STATE_CONFLICT);
        }
    }

    private void audit(
            String action, UserPrincipal actor, UUID noticeId, int version, String summary) {
        audit.log(
                new AuditCommand(
                        "OPERATION",
                        action,
                        "ops",
                        null,
                        noticeId,
                        actor.userId(),
                        actor.getUsername(),
                        summary,
                        Map.of("noticeId", noticeId, "version", version)));
    }

    private UserPrincipal actor() {
        return actor("ops:maintenance:manage");
    }

    private UserPrincipal actor(String permission) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserPrincipal principal)) {
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        }
        if (!permissions.has(principal.userId(), permission))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        return principal;
    }

    private static MaintenanceNoticeView view(NoticeRow row) {
        return new MaintenanceNoticeView(
                row.id(),
                row.createdAt(),
                row.title(),
                row.plannedStartAt(),
                row.expectedEndAt(),
                row.expectedImpact(),
                row.securityNote(),
                row.waitMinutes(),
                row.status(),
                row.startedAt(),
                row.endedAt(),
                row.version());
    }

    private static NoticeRow mapNotice(java.sql.ResultSet rs, int rowNum)
            throws java.sql.SQLException {
        return new NoticeRow(
                rs.getObject("id", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getString("title"),
                rs.getObject("planned_start_at", OffsetDateTime.class),
                rs.getObject("expected_end_at", OffsetDateTime.class),
                rs.getString("expected_impact"),
                rs.getString("security_note"),
                rs.getInt("notice_wait_minutes"),
                rs.getString("status"),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("ended_at", OffsetDateTime.class),
                rs.getInt("version"));
    }

    private record NoticeRow(
            UUID id,
            OffsetDateTime createdAt,
            String title,
            OffsetDateTime plannedStartAt,
            OffsetDateTime expectedEndAt,
            String expectedImpact,
            String securityNote,
            int waitMinutes,
            String status,
            OffsetDateTime startedAt,
            OffsetDateTime endedAt,
            int version) {}
}
