package com.plant.eam.iam.app;

import com.plant.eam.iam.api.CurrentUser;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RecordWebLogoutService {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public RecordWebLogoutService(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Transactional
    public void record(CurrentUser user, String remoteAddress, String userAgent) {
        jdbcTemplate.update(
                "insert into sys.iam_login_log (user_id, username, login_type, channel, ip, user_agent, result, logged_at) values (?, ?, 'LOGOUT', 'WEB', ?, ?, 'SUCCESS', ?)",
                user.id(),
                user.username(),
                remoteAddress,
                IamLoginLog.truncateUserAgent(userAgent),
                OffsetDateTime.now(clock));
    }
}
