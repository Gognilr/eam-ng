package com.plant.eam.integration.app;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class IntegrationProbeService {

    private final JdbcTemplate jdbcTemplate;
    private final IntegrationConfigurationService configurationService;

    IntegrationProbeService(
            JdbcTemplate jdbcTemplate, IntegrationConfigurationService configurationService) {
        this.jdbcTemplate = jdbcTemplate;
        this.configurationService = configurationService;
    }

    int probeDownIntegrations() {
        List<String> codes =
                jdbcTemplate.queryForList(
                        "select code from sys.itg_config where enabled = true and status = 'DOWN' order by code",
                        String.class);
        for (String code : codes) {
            configurationService.test(code);
        }
        return codes.size();
    }
}
