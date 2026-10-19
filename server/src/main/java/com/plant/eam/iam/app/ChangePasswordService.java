package com.plant.eam.iam.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.domain.IamErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ChangePasswordService {

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicyService passwordPolicyService;
    private final ParamApi paramApi;
    private final Clock clock;

    public ChangePasswordService(
            JdbcTemplate jdbcTemplate,
            PasswordEncoder passwordEncoder,
            PasswordPolicyService passwordPolicyService,
            ParamApi paramApi,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.passwordPolicyService = passwordPolicyService;
        this.paramApi = paramApi;
        this.clock = clock;
    }

    @Transactional
    public void changePassword(UUID userId, String currentPassword, String newPassword) {
        String currentHash =
                jdbcTemplate.queryForObject(
                        "select password_hash from sys.iam_user where id = ? and status = 'ACTIVE' for update",
                        String.class,
                        userId);
        if (currentHash == null || !passwordEncoder.matches(currentPassword, currentHash)) {
            throw new BizException(IamErrors.CURRENT_PASSWORD_INVALID);
        }
        passwordPolicyService.requireCompliant(newPassword);
        if (passwordEncoder.matches(newPassword, currentHash)) {
            throw new BizException(IamErrors.PASSWORD_SAME_AS_CURRENT);
        }

        int historyLimit = paramApi.requiredInteger("iam.password.history");
        List<String> previousHashes =
                jdbcTemplate.query(
                        "select password_hash from sys.iam_password_history where user_id = ? order by created_at desc limit ?",
                        (rs, rowNum) -> rs.getString(1),
                        userId,
                        historyLimit);
        if (previousHashes.stream().anyMatch(hash -> passwordEncoder.matches(newPassword, hash))) {
            throw new BizException(IamErrors.PASSWORD_RECENTLY_USED);
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.iam_password_history (user_id, password_hash, created_at) values (?, ?, ?)",
                userId,
                currentHash,
                now);
        jdbcTemplate.update(
                "update sys.iam_user set password_hash = ?, password_changed_at = ?, must_change_password = false, failed_count = 0, locked_until = null, updated_at = ?, version = version + 1 where id = ?",
                passwordEncoder.encode(newPassword),
                now,
                now,
                userId);
    }
}
