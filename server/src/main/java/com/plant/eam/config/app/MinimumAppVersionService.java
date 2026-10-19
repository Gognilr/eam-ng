package com.plant.eam.config.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ConfigParameterView;
import com.plant.eam.config.api.MinimumAppVersionApi;
import com.plant.eam.config.domain.ConfigErrors;
import java.math.BigInteger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MinimumAppVersionService implements MinimumAppVersionApi {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_VERSION_TEXT_LIMIT = 64;

    private static final String CODE = "sync.min-app-version";
    private final JdbcTemplate jdbc;
    private final ConfigManagementService configuration;

    public MinimumAppVersionService(JdbcTemplate jdbc, ConfigManagementService configuration) {
        this.jdbc = jdbc;
        this.configuration = configuration;
    }

    @Override
    @Transactional
    public ConfigParameterView raiseMinimumVersion(String minimumVersion) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserPrincipal actor)
                || actor.mustChangePassword()
                || authentication.getAuthorities().stream()
                        .noneMatch(
                                authority ->
                                        "ops:maintenance:min-app-version"
                                                .equals(authority.getAuthority()))) {
            throw new BizException(CommonErrors.ACCESS_DENIED);
        }
        String[] target = parts(minimumVersion);
        var states =
                jdbc.query(
                        "select coalesce(value,default_value) as value, version from sys.cfg_param where code=? for update",
                        (row, index) -> new State(row.getString("value"), row.getLong("version")),
                        CODE);
        if (states.size() != 1) throw new BizException(ConfigErrors.CONFIGURATION_NOT_FOUND, CODE);
        State state = states.getFirst();
        String[] current = parts(state.value());
        for (int i = 0; i < target.length; i++) {
            int order = new BigInteger(target[i]).compareTo(new BigInteger(current[i]));
            if (order < 0)
                throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "最低 App 版本不可降低");
            if (order > 0) break;
        }
        return configuration.updateParameter(CODE, minimumVersion, state.version());
    }

    private static String[] parts(String version) {
        // hardcode-ok: Q-416：版本字符串解析预算64字符，实际最低版本仍来自参数。
        if (version == null
                || version.length() > PROTOCOL_VERSION_TEXT_LIMIT
                || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "最低 App 版本必须是三段数字版本");
        }
        return version.split("\\.");
    }

    private record State(String value, long version) {}
}
