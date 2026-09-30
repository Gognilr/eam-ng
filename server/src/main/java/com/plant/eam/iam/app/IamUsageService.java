package com.plant.eam.iam.app;

import com.plant.eam.iam.api.IamUsageApi;
import java.time.OffsetDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class IamUsageService implements IamUsageApi {
    private final JdbcTemplate jdbc;

    IamUsageService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public LoginCounts loginCounts(OffsetDateTime from, OffsetDateTime to) {
        if (from == null || to == null || !from.isBefore(to))
            throw new IllegalArgumentException("统计时间窗无效");
        long active =
                jdbc.queryForObject(
                        "select count(*) from sys.iam_user where status='ACTIVE'", Long.class);
        long logged =
                jdbc.queryForObject(
                        "select count(distinct u.id) from sys.iam_user u join sys.iam_login_log l on l.user_id=u.id where u.status='ACTIVE' and l.login_type='PASSWORD' and l.result='SUCCESS' and l.logged_at>=? and l.logged_at<?",
                        Long.class,
                        from,
                        to);
        return new LoginCounts(active, logged, active == 0 ? null : (double) logged / active);
    }
}
