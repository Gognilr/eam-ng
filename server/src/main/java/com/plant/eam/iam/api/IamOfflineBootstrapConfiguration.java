package com.plant.eam.iam.api;

import com.plant.eam.iam.IamOfflineBootstrapWiring;
import com.plant.eam.iam.spi.LocalBootstrapOperator;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
@Profile("offline-bootstrap")
@org.springframework.boot.autoconfigure.condition.ConditionalOnNotWebApplication
@Import(IamOfflineBootstrapWiring.class)
public class IamOfflineBootstrapConfiguration {
    public LocalBootstrapOperator localBootstrapOperator() {
        return new IamOfflineBootstrapWiring().localBootstrapOperator();
    }

    /** 在离线执行迁移前拒绝已有账号或封存标记；此处只读取 IAM 自有表。 */
    public void requireEmptyDatabase(JdbcTemplate jdbc) {
        if (Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "select to_regclass('sys.iam_user') is not null", Boolean.class))
                && !Boolean.FALSE.equals(
                        jdbc.queryForObject(
                                "select exists(select 1 from sys.iam_user)", Boolean.class))) {
            throw new IllegalStateException("首次管理员初始化入口已关闭");
        }
        if (Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "select to_regclass('sys.iam_initialization') is not null",
                                Boolean.class))
                && !Boolean.FALSE.equals(
                        jdbc.queryForObject(
                                "select exists(select 1 from sys.iam_initialization)",
                                Boolean.class))) {
            throw new IllegalStateException("首次管理员初始化入口已封存");
        }
    }
}
