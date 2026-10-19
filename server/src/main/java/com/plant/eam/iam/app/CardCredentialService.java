package com.plant.eam.iam.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.iam.api.MobileIdentityApi.MobileTerminal;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.org.api.OrgQueryApi;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Binds and unbinds card credentials without storing or auditing the raw UID. */
@Service
public class CardCredentialService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final SensitiveFieldApi sensitiveFields;
    private final UserQueryApi users;
    private final OrgQueryApi organizations;
    private final CurrentUserApi currentUser;
    private final MobileIdentityApi mobileIdentity;
    private final AuditApi audit;
    private final Clock clock;

    public CardCredentialService(
            JdbcTemplate jdbc,
            SensitiveFieldApi sensitiveFields,
            UserQueryApi users,
            OrgQueryApi organizations,
            CurrentUserApi currentUser,
            MobileIdentityApi mobileIdentity,
            AuditApi audit,
            Clock clock) {
        this.jdbc = jdbc;
        this.sensitiveFields = sensitiveFields;
        this.users = users;
        this.organizations = organizations;
        this.currentUser = currentUser;
        this.mobileIdentity = mobileIdentity;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(noRollbackFor = BizException.class)
    public void bindFromCurrentTerminal(UUID userId, int expectedVersion, String rawUid) {
        CurrentUser operator = currentUser.current();
        MobileTerminal terminal = mobileIdentity.currentTerminal();
        if (!"SHARED".equals(terminal.mode()) || !mobileIdentity.currentUserWithinTerminalScope()) {
            reject(operator, "拒绝绑定 IC 卡：终端或操作人范围无效", CommonErrors.ACCESS_DENIED.code());
            throw new BizException(CommonErrors.ACCESS_DENIED);
        }
        String cardUid;
        try {
            cardUid = MobileOfflineCardHasher.canonicalUid(rawUid);
        } catch (IllegalArgumentException exception) {
            reject(operator, "拒绝绑定 IC 卡：UID 格式无效", CommonErrors.VALIDATION_FAILED.code());
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }
        UserRef user = users.user(userId).filter(UserRef::active).orElse(null);
        if (user == null
                || terminal.ownerOrgId() == null
                || user.orgUnitId() == null
                || !organizations.isUnder(user.orgUnitId(), terminal.ownerOrgId())) {
            reject(operator, "拒绝绑定 IC 卡：目标人员超出终端范围", CommonErrors.NOT_FOUND.code());
            throw new BizException(CommonErrors.NOT_FOUND);
        }
        AccountState account = lockAccount(userId);
        if (account == null
                || !"ACTIVE".equals(account.status())
                || "SYSTEM".equals(account.userType())) {
            reject(operator, "拒绝绑定 IC 卡：账号状态不允许", CommonErrors.NOT_FOUND.code());
            throw new BizException(CommonErrors.NOT_FOUND);
        }
        if (account.version() != expectedVersion) {
            reject(operator, "拒绝绑定 IC 卡：账号版本冲突", CommonErrors.VERSION_CONFLICT.code());
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }

        String cardHmac = sensitiveFields.protect(cardUid).hash();
        boolean alreadyBound =
                Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "select exists(select 1 from sys.iam_user where card_uid_hmac = ? and id <> ?)",
                                Boolean.class,
                                cardHmac,
                                userId));
        if (alreadyBound) {
            reject(operator, "拒绝绑定 IC 卡：该卡已绑定", CommonErrors.VERSION_CONFLICT.code());
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        String salt = MobileOfflineCardHasher.newSalt(RANDOM);
        String offlineHash = MobileOfflineCardHasher.sha256(cardUid, salt);
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbc.update(
                        "update sys.iam_user set card_uid_hmac = ?, card_uid_sha = ?, card_uid_salt = ?, card_bound_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        cardHmac,
                        offlineHash,
                        salt,
                        now,
                        now,
                        operator.id(),
                        userId,
                        expectedVersion);
        if (updated != 1) {
            reject(operator, "拒绝绑定 IC 卡：账号版本冲突", CommonErrors.VERSION_CONFLICT.code());
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        record(operator, userId, "绑定 IC 卡", "SUCCESS", Map.of("version", expectedVersion));
    }

    @Transactional(noRollbackFor = BizException.class)
    public void unbind(UUID userId, int expectedVersion) {
        CurrentUser operator = currentUser.current();
        AccountState account = lockAccount(userId);
        if (account == null) {
            reject(operator, "拒绝解绑 IC 卡：账号不存在", CommonErrors.NOT_FOUND.code());
            throw new BizException(CommonErrors.NOT_FOUND);
        }
        if (account.version() != expectedVersion) {
            reject(operator, "拒绝解绑 IC 卡：账号版本冲突", CommonErrors.VERSION_CONFLICT.code());
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbc.update(
                        "update sys.iam_user set card_uid_hmac = null, card_uid_sha = null, card_uid_salt = null, card_bound_at = null, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        now,
                        operator.id(),
                        userId,
                        expectedVersion);
        if (updated != 1) {
            reject(operator, "拒绝解绑 IC 卡：账号版本冲突", CommonErrors.VERSION_CONFLICT.code());
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        record(operator, userId, "解绑 IC 卡", "SUCCESS", Map.of("version", expectedVersion));
    }

    private AccountState lockAccount(UUID userId) {
        return jdbc
                .query(
                        "select status, user_type, version from sys.iam_user where id = ? for update",
                        (rs, rowNum) ->
                                new AccountState(
                                        rs.getString("status"),
                                        rs.getString("user_type"),
                                        rs.getInt("version")),
                        userId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private void reject(CurrentUser operator, String summary, String code) {
        record(operator, operator.id(), summary, "REJECTED", Map.of("code", code));
    }

    private void record(
            CurrentUser operator,
            UUID targetUserId,
            String summary,
            String outcome,
            Map<String, Object> details) {
        audit.log(
                new AuditCommand(
                        "SECURITY",
                        "iam.user.card.credential",
                        "iam",
                        "IAM_USER",
                        targetUserId,
                        operator.id(),
                        operator.username(),
                        summary,
                        Map.of("outcome", outcome, "details", details)));
    }

    private record AccountState(String status, String userType, int version) {}
}
