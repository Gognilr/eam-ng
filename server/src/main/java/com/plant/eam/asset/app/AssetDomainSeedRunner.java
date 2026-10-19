package com.plant.eam.asset.app;

import com.plant.eam.config.spi.ConfigItem;
import java.util.List;
import org.springframework.boot.*;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Q-458：仅dev/test补默认配置缺项；生产采用已授权配置包入口。 */
@Component
@Profile({"dev", "test"})
class AssetDomainSeedRunner implements ApplicationRunner {
    private final AssetDomainConfiguration domains;
    private final ObjectMapper mapper;

    AssetDomainSeedRunner(AssetDomainConfiguration domains, ObjectMapper mapper) {
        this.domains = domains;
        this.mapper = mapper;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws Exception {
        try (var in =
                new ClassPathResource("db/seed/default/asset/asset-domains.json")
                        .getInputStream()) {
            domains.initialize(mapper.readValue(in, new TypeReference<List<ConfigItem>>() {}));
        }
    }
}
