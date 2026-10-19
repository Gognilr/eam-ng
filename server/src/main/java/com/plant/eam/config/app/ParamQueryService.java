package com.plant.eam.config.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.config.domain.ConfigErrors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class ParamQueryService implements ParamApi {

    private final JdbcTemplate jdbcTemplate;

    public ParamQueryService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String requiredValue(String code) {
        return jdbcTemplate
                .queryForList(
                        "select coalesce(value, default_value) from sys.cfg_param where code = ?",
                        String.class,
                        code)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ConfigErrors.REQUIRED_PARAMETER_MISSING, code));
    }

    @Override
    public int requiredInteger(String code) {
        try {
            return Integer.parseInt(requiredValue(code));
        } catch (NumberFormatException exception) {
            throw new BizException(ConfigErrors.INVALID_PARAMETER_FORMAT, code);
        }
    }
}
