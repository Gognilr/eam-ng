package com.plant.eam.asset.support;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Q-475：需要新引用成功的测试显式建立启用目录；不替代生产默认配置。 */
public final class ClassificationCatalogFixtures {
    private ClassificationCatalogFixtures() {}

    public static void enable(JdbcTemplate jdbc, String domain, String specialty) {
        jdbc.update(
                "insert into asset.asset_domain(id,code,name) values(?,?,'验收资产域') on conflict(code) do nothing",
                UUID.randomUUID(),
                domain);
        jdbc.update(
                "insert into sys.cfg_dict_item(type_code,code,name) values('SPECIALTY',?,'验收专业') on conflict(type_code,code) do nothing",
                specialty);
    }
}
