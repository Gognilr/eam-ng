package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-012 资产域运行角色最小授权，嵌入PG实际SET LOCAL ROLE")
class AC_ASSET_012_AssetDomainDatabaseRoleTest extends AuthzScenarioSupport {
    @Test
    void runtimeRoleCanReadAndMaintainButCannotDeleteOrTruncate() {
        for (String privilege : new String[] {"SELECT", "INSERT", "UPDATE"})
            assertThat(
                            authzJdbc.queryForObject(
                                    "select has_table_privilege('eam_app','asset.asset_domain',?)",
                                    Boolean.class,
                                    privilege))
                    .as(privilege)
                    .isTrue();
        for (String privilege : new String[] {"DELETE", "TRUNCATE"})
            assertThat(
                            authzJdbc.queryForObject(
                                    "select has_table_privilege('eam_app','asset.asset_domain',?)",
                                    Boolean.class,
                                    privilege))
                    .as(privilege)
                    .isFalse();
        authzJdbc.execute("set local role eam_app");
        assertThat(authzJdbc.queryForObject("select current_user", String.class))
                .isEqualTo("eam_app");
        assertThat(authzJdbc.queryForObject("select count(*) from asset.asset_domain", Long.class))
                .isEqualTo(3);
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.asset_domain(id,code,name) values(?,?,'受控角色目录')",
                id,
                id.toString().replace("-", ""));
        assertThat(authzJdbc.update("update asset.asset_domain set enabled=false where id=?", id))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.asset_domain where id=?",
                                Boolean.class,
                                id))
                .isFalse();
        authzJdbc.execute("reset role");
    }
}
