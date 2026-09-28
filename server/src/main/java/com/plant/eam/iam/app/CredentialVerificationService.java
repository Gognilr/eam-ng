package com.plant.eam.iam.app;

import com.plant.eam.iam.api.CredentialVerificationApi;
import com.plant.eam.iam.api.CurrentUserApi;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** IAM-only access to account credential hashes for step-up verification. */
@Service
public class CredentialVerificationService implements CredentialVerificationApi {

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final CurrentUserApi currentUserApi;

    public CredentialVerificationService(
            JdbcTemplate jdbcTemplate,
            PasswordEncoder passwordEncoder,
            CurrentUserApi currentUserApi) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.currentUserApi = currentUserApi;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean verifyCurrentPassword(String password) {
        if (password == null || password.isBlank()) return false;
        String hash =
                jdbcTemplate
                        .query(
                                "select password_hash from sys.iam_user where id = ? and status = 'ACTIVE'",
                                (rs, rowNum) -> rs.getString("password_hash"),
                                currentUserApi.current().id())
                        .stream()
                        .findFirst()
                        .orElse(null);
        return hash != null && passwordEncoder.matches(password, hash);
    }
}
