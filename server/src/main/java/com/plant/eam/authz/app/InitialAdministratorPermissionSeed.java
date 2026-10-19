package com.plant.eam.authz.app;

import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModulePermissionDef;
import java.io.InputStream;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Q-281：只在一次性离线引导事务中采用随受信发布包交付的明确权限种子。 */
public final class InitialAdministratorPermissionSeed {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final List<EamModule> modules;
    private final Clock clock;

    public InitialAdministratorPermissionSeed(
            JdbcTemplate jdbc, ObjectMapper mapper, List<EamModule> modules, Clock clock) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.modules = List.copyOf(modules);
        this.clock = clock;
    }

    void configureEmptyRole(UUID roleId) {
        if (!Boolean.FALSE.equals(
                jdbc.queryForObject(
                        "select exists(select 1 from sys.auth_role_permission where role_id=?) or exists(select 1 from sys.auth_scope_rule where role_id=?)",
                        Boolean.class,
                        roleId,
                        roleId))) {
            throw new IllegalStateException("首次管理员角色已有配置，拒绝覆盖");
        }
        var catalog = new LinkedHashMap<String, ModulePermissionDef>();
        for (EamModule module : modules) {
            // hardcode-ok: Q-281 引导上下文固定只允许身份、权限、配置、运维模块。
            if (!Set.of("iam", "authz", "config", "ops").contains(module.code())) {
                throw new IllegalStateException("初始管理员目录包含业务模块");
            }
            for (ModulePermissionDef permission : module.permissions()) {
                if (!module.code().equals(permission.moduleCode())
                        || catalog.putIfAbsent(permission.code(), permission) != null) {
                    throw new IllegalStateException("初始管理员权限目录冲突");
                }
            }
        }
        try (InputStream input =
                new ClassPathResource("db/seed/default/authz/initial-administrator.json")
                        .getInputStream()) {
            var seed = mapper.readTree(input);
            if (!"SYS_ADMIN".equals(seed.path("roleCode").asString())
                    || !seed.path("permissions").isArray()) {
                throw new IllegalStateException("初始管理员权限种子无效");
            }
            Set<String> codes = new LinkedHashSet<>();
            for (var node : seed.path("permissions")) {
                String code = node.asString();
                if (!codes.add(code) || !catalog.containsKey(code))
                    throw new IllegalStateException("初始权限未由实际模块声明");
            }
            if (codes.isEmpty()) throw new IllegalStateException("初始管理员权限为空");
            for (String code : codes) {
                ModulePermissionDef permission = catalog.get(code);
                jdbc.update(
                        "insert into sys.auth_permission(code,module_code,name,perm_type,parent_code,sort,synced_at) values(?,?,?,?,?,?,?) on conflict(code) do nothing",
                        code,
                        permission.moduleCode(),
                        permission.name(),
                        permission.type(),
                        permission.parentCode(),
                        permission.sort(),
                        OffsetDateTime.now(clock));
                Boolean matches =
                        jdbc.queryForObject(
                                "select module_code=? and not deprecated from sys.auth_permission where code=?",
                                Boolean.class,
                                permission.moduleCode(),
                                code);
                if (!Boolean.TRUE.equals(matches)) throw new IllegalStateException("初始权限与已有目录不一致");
                jdbc.update(
                        "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                        roleId,
                        code);
            }
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("初始管理员权限种子不可读");
        }
    }
}
