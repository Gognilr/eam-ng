package com.plant.eam.iam.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.domain.IamErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UnlockIamAccountService {

    private final JdbcTemplate jdbcTemplate;
    private final CurrentUserApi currentUserApi;
    private final AuditApi auditApi;
    private final Clock clock;

    public UnlockIamAccountService(
            JdbcTemplate jdbcTemplate,
            CurrentUserApi currentUserApi,
            AuditApi auditApi,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.currentUserApi = currentUserApi;
        this.auditApi = auditApi;
        this.clock = clock;
    }

    @Transactional
    public void unlock(UUID userId, int expectedVersion) {
        AccountState account =
                jdbcTemplate
                        .query(
                                "select status, version from sys.iam_user where id = ? for update",
                                (rs, rowNum) ->
                                        new AccountState(
                                                rs.getString("status"), rs.getInt("version")),
                                userId)
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
        if (account.version() != expectedVersion) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        if (!"LOCKED".equals(account.status())) {
            throw new BizException(IamErrors.ACCOUNT_NOT_LOCKED);
        }

        var operator = currentUserApi.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update sys.iam_user set status = 'ACTIVE', failed_count = 0, locked_until = null, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'LOCKED' and version = ?",
                        now,
                        operator.id(),
                        userId,
                        expectedVersion);
        if (updated != 1) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        auditApi.log(
                new AuditCommand(
                        "SECURITY",
                        "iam.user.unlock",
                        "iam",
                        "IAM_USER",
                        userId,
                        operator.id(),
                        operator.username(),
                        "管理员解锁账号",
                        Map.of("version", expectedVersion)));
    }

    private record AccountState(String status, int version) {}
}
