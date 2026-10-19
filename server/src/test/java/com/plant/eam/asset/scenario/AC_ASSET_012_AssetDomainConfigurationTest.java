package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.plant.eam.asset.app.AssetDomainConfiguration;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.config.spi.*;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DemoIntegrationTest
@DisplayName("AC-ASSET-012 资产域配置资源、无删除导入及真实审计回滚，嵌入PG")
class AC_ASSET_012_AssetDomainConfigurationTest extends AuthzScenarioSupport {
    @Autowired AssetDomainConfiguration domains;
    @Autowired ApplicationContext context;

    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void loginConfiguration() throws Exception {
        var u = createDemoUsers();
        UUID role = authorRoleId(u);
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:package:import'),(?,'sys:package:export')",
                role,
                role);
        var session = login(u.authorUsername(), u.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    ConfigItem item(String code, boolean enabled) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("description", null);
        content.put("enabled", enabled);
        return new ConfigItem(code, "维护域名称", content, null);
    }

    @Test
    void seedDoesNotOverwriteConfiguredDomainAndHasNoSingleRootColumn() throws Exception {
        authzJdbc.update("update asset.asset_domain set name='现场名称',enabled=false where code='QC'");
        ((ApplicationRunner) context.getBean("assetDomainSeedRunner"))
                .run(new DefaultApplicationArguments());
        assertThat(
                        authzJdbc.queryForObject(
                                "select name from asset.asset_domain where code='QC'",
                                String.class))
                .isEqualTo("现场名称");
        assertThat(
                        authzJdbc.queryForObject(
                                "select enabled from asset.asset_domain where code='QC'",
                                Boolean.class))
                .isFalse();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from information_schema.columns where table_schema='asset' and table_name='asset_domain' and column_name='root_class_id'",
                                Long.class))
                .isZero();
        assertThat(authzJdbc.queryForObject("select count(*) from asset.asset_domain", Long.class))
                .isEqualTo(3);
    }

    @Test
    void importRetainsNaturalKeyAndOthersWithAuditAndDiff() throws Exception {
        loginConfiguration();
        UUID before =
                authzJdbc.queryForObject(
                        "select id from asset.asset_domain where code='IT'", UUID.class);
        var incoming = List.of(item("IT", false));
        assertThat(domains.diff(incoming).entries().getFirst().changeType())
                .isEqualTo(ConfigChangeType.MODIFIED);
        domains.apply(incoming, ConfigApplyMode.ADD_AND_UPDATE);
        assertThat(
                        authzJdbc.queryForObject(
                                "select id from asset.asset_domain where code='IT'", UUID.class))
                .isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.asset_domain where code='IT'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(domains.diff(incoming).entries().getFirst().changeType())
                .isEqualTo(ConfigChangeType.SAME);
        assertThat(domains.export(new ExportScope(Set.of())).size()).isEqualTo(3);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.domain.configure' and doc_id=?",
                                Long.class,
                                before))
                .isEqualTo(1);
    }

    @Test
    void auditFailureRollsBackConfigurationAndAudit() throws Exception {
        loginConfiguration();
        long auditBefore =
                authzJdbc.queryForObject(
                        "select count(*) from sys.aud_log where action='asset.domain.configure'",
                        Long.class);
        var before =
                authzJdbc.queryForMap("select * from asset.asset_domain where code='PRODUCTION'");
        doAnswer(
                        call -> {
                            AuditCommand cmd = call.getArgument(0);
                            Object result = call.callRealMethod();
                            if ("asset.domain.configure".equals(cmd.action()))
                                throw new IllegalStateException("受控审计失败");
                            return result;
                        })
                .when(audit)
                .log(any());
        assertThatThrownBy(
                        () ->
                                domains.apply(
                                        List.of(item("PRODUCTION", false)),
                                        ConfigApplyMode.ADD_AND_UPDATE))
                .isInstanceOf(IllegalStateException.class);
        assertThat(
                        authzJdbc.queryForMap(
                                "select * from asset.asset_domain where code='PRODUCTION'"))
                .isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.domain.configure'",
                                Long.class))
                .isEqualTo(auditBefore);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where action='asset.domain.configure' and doc_id=?",
                                Long.class,
                                before.get("id")))
                .isZero();
    }
}
