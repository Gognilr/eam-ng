package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.util.UUID;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@DemoIntegrationTest
@DisplayName("AC-ASSET-002 两真实数据库连接并发争用启用位号")
class AC_ASSET_002_LocationConcurrencyTest extends PostgresTestSupport {
    @Autowired DataSource source;
    @Autowired JdbcTemplate jdbc;

    @Test
    void onlyOneConcurrentActiveTagCanCommit() throws Exception {
        String tag = "P-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<String> insert =
                    () -> {
                        try (var connection = source.getConnection()) {
                            connection.setAutoCommit(false);
                            UUID id = UUID.randomUUID();
                            try (var statement =
                                    connection.prepareStatement(
                                            "insert into asset.location(id,path,depth,node_type,code,tag_no,name) values(?,?,1,'TAG',?,?,'并发测试位置')")) {
                                statement.setObject(1, id);
                                statement.setString(2, "/" + id + "/");
                                statement.setString(3, id.toString().substring(0, 20));
                                statement.setString(4, tag);
                                ready.countDown();
                                if (!start.await(20, TimeUnit.SECONDS))
                                    throw new IllegalStateException("并发启动超时");
                                statement.executeUpdate();
                                connection.commit();
                                return "COMMIT";
                            } catch (java.sql.SQLException failure) {
                                connection.rollback();
                                return failure.getSQLState();
                            }
                        }
                    };
            var first = executor.submit(insert);
            var second = executor.submit(insert);
            assertThat(ready.await(20, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(
                            java.util.List.of(
                                    first.get(30, TimeUnit.SECONDS),
                                    second.get(30, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("COMMIT", "23505");
            assertThat(
                            jdbc.queryForObject(
                                    "select count(*) from asset.location where tag_no=? and status='ACTIVE'",
                                    Long.class,
                                    tag))
                    .isEqualTo(1L);
        }
    }
}
