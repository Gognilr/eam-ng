package com.plant.eam.iam.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.org.api.OrgQueryApi;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;

/** PIN 复核在独立事务中提交，避免审计签名事务回滚失败计数和安全审计。 */
@Service
public class SignatureReauthenticationService {

    private static final Set<String> METHODS = Set.of("PIN", "QR_PIN", "CARD_PIN");
    private static final JsonFactory STRICT_JSON =
            JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final SensitiveFieldApi sensitiveFields;
    private final UserQueryApi users;
    private final OrgQueryApi organizations;
    private final ParamApi parameters;
    private final AuditApi audit;
    private final Clock clock;

    public SignatureReauthenticationService(
            JdbcTemplate jdbc,
            PasswordEncoder passwordEncoder,
            SensitiveFieldApi sensitiveFields,
            UserQueryApi users,
            OrgQueryApi organizations,
            ParamApi parameters,
            AuditApi audit,
            Clock clock) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.sensitiveFields = sensitiveFields;
        this.users = users;
        this.organizations = organizations;
        this.parameters = parameters;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean verify(
            String method,
            String rawCredential,
            UUID userId,
            UUID actorDeviceId,
            TerminalContext terminal) {
        if (method == null || !METHODS.contains(method) || userId == null || terminal == null) {
            recordFailureInTransaction(method, userId);
            return false;
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!trustedTerminal(terminal, now)
                || !Objects.equals(actorDeviceId, terminal.deviceId())
                || !methodMatchesTerminal(method, terminal)) {
            recordFailureInTransaction(method, userId);
            return false;
        }

        Credential credential = parseCredential(method, rawCredential);
        if (credential == null) {
            recordFailureInTransaction(method, userId);
            return false;
        }

        List<Account> matches =
                switch (method) {
                    case "PIN" -> accountById(userId);
                    case "QR_PIN" -> accountByQr(credential.identityCredential());
                    case "CARD_PIN" -> accountByCard(credential.identityCredential());
                    default -> List.of();
                };
        if (matches.size() != 1) {
            recordFailureInTransaction(method, userId);
            return false;
        }

        Account account = matches.getFirst();
        if (!userId.equals(account.id())
                || !"ACTIVE".equals(account.status())
                || "SYSTEM".equals(account.userType())
                || !activeAndInTerminalScope(account, terminal)) {
            recordFailureInTransaction(method, userId);
            return false;
        }

        if (account.pinLockedUntil() != null && account.pinLockedUntil().isAfter(now)) {
            recordFailureInTransaction(method, userId);
            return false;
        }
        String pin = "PIN".equals(method) ? rawCredential : credential.pin();
        if (account.pinHash() == null
                || !validPinFormat(pin)
                || !passwordEncoder.matches(pin, account.pinHash())) {
            recordPinFailure(account, now);
            recordFailureInTransaction(method, userId);
            return false;
        }

        jdbc.update(
                "update sys.iam_user set pin_failed_count = 0, pin_locked_until = null, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and (pin_failed_count <> 0 or pin_locked_until is not null)",
                now,
                userId,
                userId);
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(String method, UUID actorId) {
        recordFailureInTransaction(method, actorId);
    }

    private List<Account> accountById(UUID userId) {
        return jdbc.query(
                "select id, person_id, user_type, status, pin_hash, pin_failed_count, pin_locked_until from sys.iam_user where id = ? for update",
                this::accountRow,
                userId);
    }

    private List<Account> accountByQr(String payload) {
        if (!QrTokenPayload.isCanonical(payload)) return List.of();
        SensitiveFieldApi.ProtectedValue protectedValue = sensitiveFields.protect(payload);
        if (protectedValue.hash() == null || protectedValue.hash().isBlank()) return List.of();
        return jdbc.query(
                "select id, person_id, user_type, status, pin_hash, pin_failed_count, pin_locked_until from sys.iam_user where qr_token_hmac = ? for update",
                this::accountRow,
                protectedValue.hash());
    }

    private List<Account> accountByCard(String uid) {
        String canonical;
        try {
            canonical = MobileOfflineCardHasher.canonicalUid(uid);
        } catch (IllegalArgumentException exception) {
            return List.of();
        }
        SensitiveFieldApi.ProtectedValue protectedValue = sensitiveFields.protect(canonical);
        if (protectedValue.hash() == null || protectedValue.hash().isBlank()) return List.of();
        return jdbc.query(
                "select id, person_id, user_type, status, pin_hash, pin_failed_count, pin_locked_until from sys.iam_user where card_uid_hmac = ? for update",
                this::accountRow,
                protectedValue.hash());
    }

    private Account accountRow(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Account(
                rs.getObject("id", UUID.class),
                rs.getObject("person_id", UUID.class),
                rs.getString("user_type"),
                rs.getString("status"),
                rs.getString("pin_hash"),
                rs.getInt("pin_failed_count"),
                rs.getObject("pin_locked_until", OffsetDateTime.class));
    }

    private boolean activeAndInTerminalScope(Account account, TerminalContext terminal) {
        UserRef user = users.user(account.id()).filter(UserRef::active).orElse(null);
        if (user == null || !Objects.equals(user.personId(), account.personId())) return false;
        if ("PERSONAL".equals(terminal.mode())) {
            return Objects.equals(terminal.ownerUserId(), account.id());
        }
        return terminal.ownerOrgId() != null
                && user.orgUnitId() != null
                && organizations.isUnder(user.orgUnitId(), terminal.ownerOrgId());
    }

    private boolean trustedTerminal(TerminalContext terminal, OffsetDateTime now) {
        if (terminal.deviceId() == null
                || terminal.fingerprint() == null
                || !terminal.fingerprint().matches("[0-9a-f]{64}")
                || !"ACTIVE".equals(terminal.status())) return false;
        List<TerminalState> states =
                jdbc.query(
                        "select d.mode, d.owner_org_id, d.owner_user_id from sys.iam_device d join sys.iam_device_cert c on c.device_id = d.id where d.id = ? and d.status = 'ACTIVE' and c.fingerprint = ? and c.status = 'VALID' and c.revoked_at is null and c.not_before <= ? and c.not_after > ?",
                        (rs, row) ->
                                new TerminalState(
                                        rs.getString("mode"),
                                        rs.getObject("owner_org_id", UUID.class),
                                        rs.getObject("owner_user_id", UUID.class)),
                        terminal.deviceId(),
                        terminal.fingerprint(),
                        now,
                        now);
        return states.size() == 1
                && Objects.equals(states.getFirst().mode(), terminal.mode())
                && Objects.equals(states.getFirst().ownerOrgId(), terminal.ownerOrgId())
                && Objects.equals(states.getFirst().ownerUserId(), terminal.ownerUserId());
    }

    private boolean methodMatchesTerminal(String method, TerminalContext terminal) {
        return switch (method) {
            case "PIN" -> "PERSONAL".equals(terminal.mode());
            case "QR_PIN", "CARD_PIN" -> "SHARED".equals(terminal.mode());
            default -> false;
        };
    }

    private Credential parseCredential(String method, String rawCredential) {
        if ("PIN".equals(method)) {
            return rawCredential == null ? null : new Credential(null, rawCredential);
        }
        if (rawCredential == null || hasWhitespaceOutsideStrings(rawCredential)) return null;
        try (JsonParser parser = STRICT_JSON.createParser(rawCredential)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) return null;
            String identityCredential = null;
            String pin = null;
            Set<String> fields = new HashSet<>();
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
                if (token != JsonToken.PROPERTY_NAME) return null;
                String name = parser.currentName();
                if (!fields.add(name)) return null;
                if (parser.nextToken() != JsonToken.VALUE_STRING) return null;
                if ("credential".equals(name)) identityCredential = parser.getText();
                else if ("pin".equals(name)) pin = parser.getText();
                else return null;
            }
            if (parser.nextToken() != null
                    || !fields.equals(Set.of("credential", "pin"))
                    || identityCredential == null
                    || pin == null) return null;
            return new Credential(identityCredential, pin);
        } catch (JacksonException exception) {
            return null;
        }
    }

    private boolean hasWhitespaceOutsideStrings(String json) {
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < json.length(); i++) {
            char value = json.charAt(i);
            if (inString) {
                if (escaped) escaped = false;
                else if (value == '\\') escaped = true;
                else if (value == '"') inString = false;
            } else if (value == '"') inString = true;
            else if (Character.isWhitespace(value)) return true;
        }
        return false;
    }

    private boolean validPinFormat(String pin) {
        if (pin == null) return false;
        int length = parameters.requiredInteger("iam.pin.length");
        return length > 0 && pin.length() == length && pin.matches("[0-9]+");
    }

    private void recordPinFailure(Account account, OffsetDateTime now) {
        int failures = account.pinFailedCount() + 1;
        int maximum = parameters.requiredInteger("iam.pin.max-fails");
        OffsetDateTime lockedUntil =
                failures >= maximum
                        ? now.plusMinutes(parameters.requiredInteger("iam.pin.lock-minutes"))
                        : null;
        jdbc.update(
                "update sys.iam_user set pin_failed_count = ?, pin_locked_until = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                failures,
                lockedUntil,
                now,
                account.id(),
                account.id());
    }

    private void recordFailureInTransaction(String method, UUID actorId) {
        String safeMethod = method != null && METHODS.contains(method) ? method : "UNKNOWN";
        audit.log(
                new AuditCommand(
                        "SECURITY",
                        "iam.signature-terminal.reauth",
                        "iam",
                        null,
                        null,
                        actorId,
                        null,
                        "终端签名身份复核失败",
                        Map.of(
                                "method",
                                safeMethod,
                                "result",
                                "REJECTED",
                                "code",
                                IamErrors.QUICK_LOGIN_REJECTED.code())));
    }

    private record Account(
            UUID id,
            UUID personId,
            String userType,
            String status,
            String pinHash,
            int pinFailedCount,
            OffsetDateTime pinLockedUntil) {}

    private record Credential(String identityCredential, String pin) {}

    private record TerminalState(String mode, UUID ownerOrgId, UUID ownerUserId) {}
}
