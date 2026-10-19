package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** 嵌入PG实际eam_app SET ROLE权限，不是Docker登录/运行身份验收。 */
@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-001 位置及属地历史保留权限")
class AC_ASSET_001_LocationRetentionPrivilegeTest extends PostgresTestSupport {
    @Autowired JdbcTemplate jdbc;
    UUID location;
    UUID history;

    @BeforeEach
    void prepare() {
        location = UUID.randomUUID();
        history = UUID.randomUUID();
        jdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name) values(?,?,1,'AREA',?,'权限测试位置')",
                location,
                "/" + location + "/",
                location.toString().substring(0, 20));
        jdbc.update(
                "insert into asset.location_owner_hist(id,location_id,affected_count,reason,changed_by) values(?,?,0,'权限测试历史',?)",
                history,
                location,
                UUID.randomUUID());
        jdbc.execute("set local role eam_app");
    }

    void denied(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(org.springframework.dao.DataAccessException.class)
                .satisfies(
                        error ->
                                assertThat(
                                                ((java.sql.SQLException)
                                                                ((org.springframework.dao
                                                                                        .DataAccessException)
                                                                                error)
                                                                        .getRootCause())
                                                        .getSQLState())
                                        .isEqualTo("42501"));
    }

    @Test
    void locationDeleteDenied() {
        denied(() -> jdbc.update("delete from asset.location where id=?", location));
    }

    @Test
    void locationTruncateDenied() {
        denied(() -> jdbc.execute("truncate asset.location"));
    }

    @Test
    void historyUpdateDenied() {
        denied(
                () ->
                        jdbc.update(
                                "update asset.location_owner_hist set reason=? where id=?",
                                "拒绝篡改",
                                history));
    }

    @Test
    void historyDeleteDenied() {
        denied(() -> jdbc.update("delete from asset.location_owner_hist where id=?", history));
    }

    @Test
    void historyTruncateDenied() {
        denied(() -> jdbc.execute("truncate asset.location_owner_hist"));
    }
}
