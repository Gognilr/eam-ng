package com.plant.eam.approval.app;

import com.plant.eam.approval.api.ApprovalDelegationApi;
import com.plant.eam.approval.api.ApprovalDelegationCommand;
import com.plant.eam.approval.api.ApprovalDelegationView;
import com.plant.eam.approval.domain.ApprovalErrors;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserQueryApi;
import java.sql.Array;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ApprovalDelegationService implements ApprovalDelegationApi {

    private final JdbcTemplate jdbcTemplate;
    private final CurrentUserApi currentUserApi;
    private final UserQueryApi userQueryApi;
    private final AuditApi auditApi;
    private final Ids ids;
    private final Clock clock;

    public ApprovalDelegationService(
            JdbcTemplate jdbcTemplate,
            CurrentUserApi currentUserApi,
            UserQueryApi userQueryApi,
            AuditApi auditApi,
            Ids ids,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.currentUserApi = currentUserApi;
        this.userQueryApi = userQueryApi;
        this.auditApi = auditApi;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApprovalDelegationView> listMine() {
        UUID userId = currentUserApi.current().id();
        return jdbcTemplate.query(
                "select id, to_user_id, doc_types, start_at, end_at, reason, status, version from wf.apv_delegation where from_user_id = ? order by start_at desc, id",
                (rs, rowNum) -> view(rs),
                userId);
    }

    @Override
    @Transactional
    public ApprovalDelegationView create(ApprovalDelegationCommand command) {
        CurrentUser actor = currentUserApi.current();
        validate(command, actor.id());
        lockOwner(actor.id());
        assertNoOverlap(actor.id(), null, command);
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID id = ids.newId();
        jdbcTemplate.update(
                connection -> {
                    var statement =
                            connection.prepareStatement(
                                    "insert into wf.apv_delegation (id, created_at, created_by, updated_at, updated_by, version, from_user_id, to_user_id, doc_types, start_at, end_at, reason, status) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, 'ACTIVE')");
                    statement.setObject(1, id);
                    statement.setObject(2, now);
                    statement.setObject(3, actor.id());
                    statement.setObject(4, now);
                    statement.setObject(5, actor.id());
                    statement.setObject(6, actor.id());
                    statement.setObject(7, command.toUserId());
                    statement.setArray(
                            8,
                            command.docTypes() == null
                                    ? null
                                    : connection.createArrayOf(
                                            "varchar", command.docTypes().toArray()));
                    statement.setObject(9, command.startAt());
                    statement.setObject(10, command.endAt());
                    statement.setString(11, command.reason());
                    return statement;
                });
        audit(actor, "approval.delegation.create", id, "已设置审批委托", command);
        return byId(id, actor.id());
    }

    @Override
    @Transactional
    public ApprovalDelegationView update(
            UUID id, long expectedVersion, ApprovalDelegationCommand command, boolean cancelled) {
        CurrentUser actor = currentUserApi.current();
        lockOwner(actor.id());
        DelegationRow current = row(id, actor.id(), true);
        if (current.version() != expectedVersion) {
            throw new BizException(com.plant.eam.common.CommonErrors.VERSION_CONFLICT);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (cancelled) {
            int changed =
                    jdbcTemplate.update(
                            "update wf.apv_delegation set status = 'CANCELLED', revoked_at = ?, revoked_by = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and from_user_id = ? and version = ? and status = 'ACTIVE'",
                            now,
                            actor.id(),
                            now,
                            actor.id(),
                            id,
                            actor.id(),
                            expectedVersion);
            if (changed != 1) throw new BizException(ApprovalErrors.FLOW_VERSION_CONFLICT);
            audit(actor, "approval.delegation.cancel", id, "已取消审批委托", null);
            return byId(id, actor.id());
        }
        validate(command, actor.id());
        assertNoOverlap(actor.id(), id, command);
        int changed =
                jdbcTemplate.update(
                        connection -> {
                            var statement =
                                    connection.prepareStatement(
                                            "update wf.apv_delegation set to_user_id = ?, doc_types = ?, start_at = ?, end_at = ?, reason = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and from_user_id = ? and version = ? and status = 'ACTIVE'");
                            statement.setObject(1, command.toUserId());
                            statement.setArray(
                                    2,
                                    command.docTypes() == null
                                            ? null
                                            : connection.createArrayOf(
                                                    "varchar", command.docTypes().toArray()));
                            statement.setObject(3, command.startAt());
                            statement.setObject(4, command.endAt());
                            statement.setString(5, command.reason());
                            statement.setObject(6, now);
                            statement.setObject(7, actor.id());
                            statement.setObject(8, id);
                            statement.setObject(9, actor.id());
                            statement.setLong(10, expectedVersion);
                            return statement;
                        });
        if (changed != 1) throw new BizException(ApprovalErrors.FLOW_VERSION_CONFLICT);
        audit(actor, "approval.delegation.update", id, "已修改审批委托", command);
        return byId(id, actor.id());
    }

    private void validate(ApprovalDelegationCommand command, UUID fromUserId) {
        if (command == null
                || command.toUserId() == null
                || command.toUserId().equals(fromUserId)
                || command.startAt() == null
                || command.endAt() == null
                || !command.startAt().isBefore(command.endAt())
                || (command.reason() != null
                        && command.reason().length()
                                > 200) // hardcode-ok: 对应 P2 第 3.6 节 reason varchar(200) 存储列
                || (command.docTypes() != null
                        && (command.docTypes().isEmpty()
                                || command.docTypes().stream()
                                        .anyMatch(
                                                value ->
                                                        value == null
                                                                || value.isBlank()
                                                                || value.length()
                                                                        > 40) // hardcode-ok: 对应 P2
                                // 第 3.6 节 doc_types
                                // varchar(40) 数组元素
                                || command.docTypes().stream().distinct().count()
                                        != command.docTypes().size()))) {
            throw new BizException(ApprovalErrors.DELEGATION_INVALID);
        }
        if (userQueryApi.user(command.toUserId()).filter(user -> user.active()).isEmpty()) {
            throw new BizException(ApprovalErrors.DELEGATION_INVALID);
        }
    }

    private void lockOwner(UUID fromUserId) {
        List<UUID> lockedUsers =
                jdbcTemplate.query(
                        "select id from sys.iam_user where id = ? for update",
                        (rs, rowNum) -> rs.getObject("id", UUID.class),
                        fromUserId);
        if (lockedUsers.isEmpty()) throw new BizException(ApprovalErrors.DELEGATION_INVALID);
    }

    private void assertNoOverlap(
            UUID fromUserId, UUID exceptId, ApprovalDelegationCommand command) {
        List<DelegationRow> existing =
                jdbcTemplate.query(
                        "select id, from_user_id, to_user_id, doc_types, start_at, end_at, reason, status, version from wf.apv_delegation where from_user_id = ? and status = 'ACTIVE' and end_at > ? and start_at < ? and (?::uuid is null or id <> ?) for update",
                        (rs, rowNum) -> row(rs),
                        fromUserId,
                        command.startAt(),
                        command.endAt(),
                        exceptId,
                        exceptId);
        for (DelegationRow row : existing) {
            if (overlapTypes(row.docTypes(), command.docTypes())) {
                throw new BizException(ApprovalErrors.DELEGATION_CONFLICT);
            }
        }
    }

    private boolean overlapTypes(List<String> existing, List<String> requested) {
        if (existing == null || requested == null) return true;
        return existing.stream().anyMatch(requested::contains);
    }

    private ApprovalDelegationView byId(UUID id, UUID fromUserId) {
        return jdbcTemplate
                .query(
                        "select id, to_user_id, doc_types, start_at, end_at, reason, status, version from wf.apv_delegation where id = ? and from_user_id = ?",
                        (rs, rowNum) -> view(rs),
                        id,
                        fromUserId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(com.plant.eam.common.CommonErrors.NOT_FOUND));
    }

    private DelegationRow row(UUID id, UUID fromUserId, boolean lock) {
        String query =
                lock
                        ? "select id, from_user_id, to_user_id, doc_types, start_at, end_at, reason, status, version from wf.apv_delegation where id = ? and from_user_id = ? for update"
                        : "select id, from_user_id, to_user_id, doc_types, start_at, end_at, reason, status, version from wf.apv_delegation where id = ? and from_user_id = ?";
        return jdbcTemplate.query(query, (rs, rowNum) -> row(rs), id, fromUserId).stream()
                .findFirst()
                .orElseThrow(() -> new BizException(com.plant.eam.common.CommonErrors.NOT_FOUND));
    }

    private DelegationRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
        Array sqlArray = rs.getArray("doc_types");
        List<String> docTypes =
                sqlArray == null ? null : Arrays.asList((String[]) sqlArray.getArray());
        return new DelegationRow(
                rs.getObject("id", UUID.class),
                rs.getObject("from_user_id", UUID.class),
                rs.getObject("to_user_id", UUID.class),
                docTypes,
                rs.getObject("start_at", OffsetDateTime.class),
                rs.getObject("end_at", OffsetDateTime.class),
                rs.getString("reason"),
                rs.getString("status"),
                rs.getLong("version"));
    }

    private ApprovalDelegationView view(java.sql.ResultSet rs) throws java.sql.SQLException {
        Array sqlArray = rs.getArray("doc_types");
        List<String> docTypes =
                sqlArray == null ? null : Arrays.asList((String[]) sqlArray.getArray());
        return new ApprovalDelegationView(
                rs.getObject("id", UUID.class),
                rs.getObject("to_user_id", UUID.class),
                docTypes,
                rs.getObject("start_at", OffsetDateTime.class),
                rs.getObject("end_at", OffsetDateTime.class),
                rs.getString("reason"),
                rs.getString("status"),
                rs.getLong("version"));
    }

    private void audit(
            CurrentUser actor,
            String action,
            UUID id,
            String summary,
            ApprovalDelegationCommand command) {
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        action,
                        "approval",
                        "APPROVAL_DELEGATION",
                        id,
                        actor.id(),
                        actor.username(),
                        summary,
                        command == null
                                ? java.util.Map.of()
                                : java.util.Map.of(
                                        "toUserId",
                                        command.toUserId(),
                                        "docTypes",
                                        Objects.toString(command.docTypes(), "全部"),
                                        "startAt",
                                        command.startAt(),
                                        "endAt",
                                        command.endAt())));
    }

    private record DelegationRow(
            UUID id,
            UUID fromUserId,
            UUID toUserId,
            List<String> docTypes,
            OffsetDateTime startAt,
            OffsetDateTime endAt,
            String reason,
            String status,
            long version) {}
}
