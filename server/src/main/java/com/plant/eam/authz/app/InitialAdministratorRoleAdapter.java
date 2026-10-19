package com.plant.eam.authz.app;

import com.plant.eam.common.Ids;
import com.plant.eam.iam.spi.InitialAdministratorRoleGrant;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Q-273：只授予实际已配置的内置管理员角色，不以身份类型自动绕过权限/范围。 */
@Service
public class InitialAdministratorRoleAdapter implements InitialAdministratorRoleGrant {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Ids ids;
    private final InitialAdministratorPermissionSeed seed;

    @Autowired
    public InitialAdministratorRoleAdapter(JdbcTemplate jdbc, Clock clock, Ids ids) {
        this(jdbc, clock, ids, null);
    }

    public InitialAdministratorRoleAdapter(
            JdbcTemplate jdbc, Clock clock, Ids ids, InitialAdministratorPermissionSeed seed) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.ids = ids;
        this.seed = seed;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void grantConfiguredAdministrator(UUID userId) {
        // hardcode-ok: P1 5.1 已锁定的内置角色编码，不是角色名称或全权策略。
        var roles =
                jdbc.query(
                        "select id from sys.auth_role where code='SYS_ADMIN' and builtin=true and enabled=true for update",
                        (row, index) -> row.getObject(1, UUID.class));
        if (roles.size() != 1) throw new IllegalStateException("初始管理员角色未配置");
        UUID roleId = roles.getFirst();
        if (seed != null) seed.configureEmptyRole(roleId);
        Boolean configured =
                jdbc.queryForObject(
                        "select exists(select 1 from sys.auth_role_permission rp join sys.auth_permission p on p.code=rp.permission_code where rp.role_id=? and not p.deprecated)",
                        Boolean.class,
                        roleId);
        if (!Boolean.TRUE.equals(configured)) throw new IllegalStateException("初始管理员权限未配置");
        jdbc.update(
                "insert into sys.auth_user_role(id,created_at,created_by,user_id,role_id,valid_from,reason) values(?,?,?,?,?,?,?)",
                ids.newId(),
                OffsetDateTime.now(clock),
                userId,
                userId,
                roleId,
                LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai")),
                "首次可信初始化");
        jdbc.update("update sys.auth_version set version=version+1 where id=1");
    }
}
