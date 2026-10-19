package com.plant.eam.iam.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.iam.api.IamUserDisabled;
import com.plant.eam.org.api.OrgPersonLeft;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class DisableAccountOnPersonLeaveHandler {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final AuditApi auditApi;
    private final ApplicationEventPublisher eventPublisher;

    public DisableAccountOnPersonLeaveHandler(
            JdbcTemplate jdbcTemplate,
            Clock clock,
            AuditApi auditApi,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.auditApi = auditApi;
        this.eventPublisher = eventPublisher;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void personLeft(OrgPersonLeft event) {
        List<AccountRef> accounts =
                jdbcTemplate.query(
                        "select id, username from sys.iam_user where person_id = ? and status <> 'DISABLED' for update",
                        (rs, rowNum) ->
                                new AccountRef(
                                        rs.getObject("id", UUID.class), rs.getString("username")),
                        event.personId());
        for (AccountRef account : accounts) {
            OffsetDateTime now = OffsetDateTime.now(clock);
            int updated =
                    jdbcTemplate.update(
                            "update sys.iam_user set status = 'DISABLED', failed_count = 0, locked_until = null, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status <> 'DISABLED'",
                            now,
                            event.changedBy(),
                            account.id());
            if (updated == 0) {
                continue;
            }
            jdbcTemplate.update(
                    "delete from sys.spring_session where principal_name = ?", account.username());
            jdbcTemplate.update(
                    "update sys.iam_app_token set revoked_at = ?, revoke_reason = 'USER_DISABLED', updated_at = ?, updated_by = ?, version = version + 1 where user_id = ? and revoked_at is null",
                    now,
                    now,
                    event.changedBy(),
                    account.id());
            auditApi.log(
                    new AuditCommand(
                            "SECURITY",
                            "iam.user.disable.person-left",
                            "iam",
                            "IAM_USER",
                            account.id(),
                            event.changedBy(),
                            null,
                            "人员离职后自动停用账号",
                            Map.of("personId", event.personId())));
            eventPublisher.publishEvent(
                    new IamUserDisabled(account.id(), event.personId(), event.changedBy()));
        }
    }

    private record AccountRef(UUID id, String username) {}
}
