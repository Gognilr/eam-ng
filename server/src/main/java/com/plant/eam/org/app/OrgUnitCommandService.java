package com.plant.eam.org.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgAccessDataChanged;
import com.plant.eam.org.api.OrgUnitChanged;
import com.plant.eam.org.domain.OrgErrors;
import com.plant.eam.org.spi.OrgUnitUsageGuard;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Service
public class OrgUnitCommandService {

    private static final int MAX_PATH_LENGTH = 1000;

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;
    private final Ids ids;
    private final Clock clock;
    private final AuditApi auditApi;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectProvider<OrgUnitUsageGuard> usageGuardProvider;
    private final ObjectMapper objectMapper;

    public OrgUnitCommandService(
            JdbcTemplate jdbcTemplate,
            NamedParameterJdbcTemplate namedJdbcTemplate,
            Ids ids,
            Clock clock,
            AuditApi auditApi,
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<OrgUnitUsageGuard> usageGuardProvider,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = namedJdbcTemplate;
        this.ids = ids;
        this.clock = clock;
        this.auditApi = auditApi;
        this.eventPublisher = eventPublisher;
        this.usageGuardProvider = usageGuardProvider;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public OrgUnitView create(CreateUnitCommand command) {
        lockTree();
        validateType(command.typeCode());
        OrgUnitRow parent = command.parentId() == null ? null : activeUnit(command.parentId());
        UUID id = ids.newId();
        String path = parent == null ? "/" + id + "/" : parent.path() + id + "/";
        int depth = parent == null ? 1 : parent.depth() + 1;
        validatePath(path);
        validateSiblingName(command.parentId(), command.name(), null);
        String code = id.toString().replace("-", "").toUpperCase(Locale.ROOT);
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        jdbcTemplate.update(
                "insert into sys.org_unit (id, created_at, created_by, updated_at, updated_by, version, parent_id, path, depth, code, name, short_name, type_code, supervisor_post_id, sort, status, remark) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?)",
                id,
                now,
                actor.id(),
                now,
                actor.id(),
                command.parentId(),
                path,
                depth,
                code,
                command.name().strip(),
                trimToNull(command.shortName()),
                command.typeCode(),
                command.supervisorPostId(),
                command.sort() == null ? 0 : command.sort(),
                trimToNull(command.remark()));
        Map<String, Object> after =
                unitSnapshot(
                        command.parentId(), path, depth, code, command.name(), command.typeCode());
        writeChange(id, "CREATE", null, after, command.reason(), actor, now);
        audit("org.unit.create", id, "新建组织", after, actor);
        publish(id, "CREATE", now);
        return get(id);
    }

    @Transactional
    public OrgUnitView update(UUID id, UpdateUnitCommand command) {
        lockTree();
        OrgUnitRow current = lockUnit(id);
        requireVersion(current.version(), command.version());
        validateType(command.typeCode());
        validateSiblingName(current.parentId(), command.name(), id);
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        List<Change> changes = new ArrayList<>();
        if (!Objects.equals(current.name(), command.name().strip())) {
            changes.add(
                    new Change(
                            "RENAME",
                            Map.of("name", current.name()),
                            Map.of("name", command.name().strip())));
        }
        if (!Objects.equals(current.typeCode(), command.typeCode())) {
            changes.add(
                    new Change(
                            "TYPE",
                            Map.of("typeCode", current.typeCode()),
                            Map.of("typeCode", command.typeCode())));
        }
        Map<String, Object> beforeValues = new HashMap<>();
        Map<String, Object> afterValues = new HashMap<>();
        beforeValues.put("shortName", current.shortName());
        beforeValues.put("supervisorPostId", current.supervisorPostId());
        beforeValues.put("sort", current.sort());
        beforeValues.put("remark", current.remark());
        afterValues.put("shortName", trimToNull(command.shortName()));
        afterValues.put("supervisorPostId", command.supervisorPostId());
        afterValues.put("sort", command.sort() == null ? 0 : command.sort());
        afterValues.put("remark", trimToNull(command.remark()));
        if (!beforeValues.equals(afterValues)) {
            changes.add(new Change("UPDATE", beforeValues, afterValues));
        }
        if (changes.isEmpty()) {
            return get(id);
        }
        int updated =
                jdbcTemplate.update(
                        "update sys.org_unit set name = ?, short_name = ?, type_code = ?, supervisor_post_id = ?, sort = ?, remark = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        command.name().strip(),
                        trimToNull(command.shortName()),
                        command.typeCode(),
                        command.supervisorPostId(),
                        command.sort() == null ? 0 : command.sort(),
                        trimToNull(command.remark()),
                        now,
                        actor.id(),
                        id,
                        command.version());
        if (updated != 1) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
        for (Change change : changes) {
            writeChange(
                    id,
                    change.type(),
                    change.before(),
                    change.after(),
                    command.reason(),
                    actor,
                    now);
            audit(
                    "org.unit." + change.type().toLowerCase(Locale.ROOT),
                    id,
                    "修改组织",
                    change.after(),
                    actor);
            publish(id, change.type(), now);
        }
        return get(id);
    }

    @Transactional
    public OrgUnitView move(UUID id, MoveUnitCommand command) {
        lockTree();
        OrgUnitRow current = lockUnit(id);
        requireVersion(current.version(), command.version());
        if (Objects.equals(current.parentId(), command.parentId())) {
            return get(id);
        }
        OrgUnitRow parent = command.parentId() == null ? null : activeUnit(command.parentId());
        if (parent != null
                && (parent.id().equals(id) || parent.path().startsWith(current.path()))) {
            throw new BizException(OrgErrors.UNIT_CYCLE);
        }
        String newRootPath = parent == null ? "/" + id + "/" : parent.path() + id + "/";
        validatePath(newRootPath);
        validateSiblingName(command.parentId(), current.name(), id);
        List<SubtreeRow> subtree =
                jdbcTemplate.query(
                        "select id, path, depth from sys.org_unit where path like ? order by depth, id for update",
                        (rs, rowNum) ->
                                new SubtreeRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("path"),
                                        rs.getInt("depth")),
                        current.path() + "%");
        int depthDelta = (parent == null ? 1 : parent.depth() + 1) - current.depth();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        for (SubtreeRow row : subtree) {
            String newPath = newRootPath + row.path().substring(current.path().length());
            validatePath(newPath);
            jdbcTemplate.update(
                    "update sys.org_unit set parent_id = case when id = ? then ? else parent_id end, path = ?, depth = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                    id,
                    command.parentId(),
                    newPath,
                    row.depth() + depthDelta,
                    now,
                    actor.id(),
                    row.id());
        }
        Map<String, Object> before = new HashMap<>();
        before.put("parentId", current.parentId());
        before.put("path", current.path());
        Map<String, Object> after = new HashMap<>();
        after.put("parentId", command.parentId());
        after.put("path", newRootPath);
        writeChange(id, "MOVE", before, after, command.reason(), actor, now);
        audit("org.unit.move", id, "移动组织", after, actor);
        publish(id, "MOVE", now);
        return get(id);
    }

    @Transactional
    public OrgUnitView setTags(UUID id, SetUnitTagsCommand command) {
        lockTree();
        OrgUnitRow unit = lockUnit(id);
        requireVersion(unit.version(), command.version());
        Set<String> requested = new TreeSet<>(command.tagCodes());
        List<TagConfig> tagConfigs = List.of();
        if (!requested.isEmpty()) {
            tagConfigs =
                    namedJdbcTemplate.query(
                            "select code, unique_organization from sys.org_tag where code in (:codes) and enabled = true order by code for update",
                            new MapSqlParameterSource("codes", requested),
                            (rs, rowNum) ->
                                    new TagConfig(
                                            rs.getString("code"),
                                            rs.getBoolean("unique_organization")));
            if (tagConfigs.size() != requested.size()) {
                throw new BizException(OrgErrors.TAG_NOT_FOUND);
            }
        }
        Set<String> before = currentTags(id);
        if (before.equals(requested)) {
            return get(id);
        }
        for (TagConfig config : tagConfigs) {
            if (config.uniqueOrganization() && tagAssignedElsewhere(config.code(), id)) {
                throw new BizException(OrgErrors.TAG_UNIQUE_CONFLICT);
            }
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        jdbcTemplate.update("delete from sys.org_unit_tag where unit_id = ?", id);
        for (String tagCode : requested) {
            jdbcTemplate.update(
                    "insert into sys.org_unit_tag (unit_id, tag_code) values (?, ?)", id, tagCode);
        }
        int updated =
                jdbcTemplate.update(
                        "update sys.org_unit set updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        now,
                        actor.id(),
                        id,
                        command.version());
        if (updated != 1) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
        writeChange(
                id,
                "TAG",
                Map.of("tagCodes", before),
                Map.of("tagCodes", requested),
                command.reason(),
                actor,
                now);
        audit("org.unit.set-tags", id, "调整组织标签", Map.of("tagCodes", requested), actor);
        publish(id, "TAG", now);
        return get(id);
    }

    @Transactional
    public OrgUnitView disable(UUID id, StatusChangeCommand command) {
        lockTree();
        OrgUnitRow unit = lockUnit(id);
        requireVersion(unit.version(), command.version());
        if (!"ACTIVE".equals(unit.status())) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
        Long activePeople =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.org_person where org_unit_id = ? and status = 'ACTIVE'",
                        Long.class,
                        id);
        Long enabledPosts =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.org_post where org_unit_id = ? and enabled = true",
                        Long.class,
                        id);
        Long activeChildren =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.org_unit where parent_id = ? and status = 'ACTIVE'",
                        Long.class,
                        id);
        if (activeChildren != null && activeChildren > 0) {
            throw new BizException(OrgErrors.ACTIVE_CHILD_EXISTS);
        }
        if (activePeople != null && activePeople > 0 || enabledPosts != null && enabledPosts > 0) {
            throw new BizException(OrgErrors.UNIT_DISABLE_BLOCKED);
        }
        OrgUnitUsageGuard usageGuard = usageGuardProvider.getIfAvailable();
        if (usageGuard == null) {
            throw new BizException(OrgErrors.UNIT_USAGE_CHECK_UNAVAILABLE);
        }
        if (usageGuard.usedAsLocationOwner(id)) {
            throw new BizException(OrgErrors.UNIT_DISABLE_BLOCKED);
        }
        return setStatus(id, unit, "DISABLED", "DISABLE", command);
    }

    @Transactional
    public OrgUnitView enable(UUID id, StatusChangeCommand command) {
        lockTree();
        OrgUnitRow unit = lockUnit(id);
        requireVersion(unit.version(), command.version());
        if (!"DISABLED".equals(unit.status())) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
        if (unit.parentId() != null) {
            activeUnit(unit.parentId());
        }
        validateType(unit.typeCode());
        return setStatus(id, unit, "ACTIVE", "ENABLE", command);
    }

    @Transactional(readOnly = true)
    public OrgUnitView get(UUID id) {
        OrgUnitRow unit = readUnit(id);
        return toView(unit);
    }

    @Transactional(readOnly = true)
    public List<OrgUnitView> list(boolean includeDisabled) {
        return jdbcTemplate.query(
                "select id, parent_id, path, depth, code, name, short_name, type_code, supervisor_post_id, sort, status, remark, version from sys.org_unit where (? = true or status = 'ACTIVE') order by path, sort, name, id",
                (rs, rowNum) -> toView(row(rs)),
                includeDisabled);
    }

    @Transactional(readOnly = true)
    public List<OrgChangeLogView> changeLogs(UUID id) {
        readUnit(id);
        return jdbcTemplate.query(
                "select id, change_type, before_value::text, after_value::text, reason, changed_by, changed_at from sys.org_change_log where unit_id = ? order by changed_at desc, id desc",
                (rs, rowNum) ->
                        new OrgChangeLogView(
                                rs.getObject("id", UUID.class),
                                rs.getString("change_type"),
                                rs.getString("before_value"),
                                rs.getString("after_value"),
                                rs.getString("reason"),
                                rs.getObject("changed_by", UUID.class),
                                rs.getObject("changed_at", OffsetDateTime.class)),
                id);
    }

    private OrgUnitView setStatus(
            UUID id,
            OrgUnitRow unit,
            String status,
            String changeType,
            StatusChangeCommand command) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        int updated =
                jdbcTemplate.update(
                        "update sys.org_unit set status = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        status,
                        now,
                        actor.id(),
                        id,
                        command.version());
        if (updated != 1) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
        writeChange(
                id,
                changeType,
                Map.of("status", unit.status()),
                Map.of("status", status),
                command.reason(),
                actor,
                now);
        audit(
                "org.unit." + changeType.toLowerCase(Locale.ROOT),
                id,
                "变更组织状态",
                Map.of("status", status),
                actor);
        publish(id, changeType, now);
        return get(id);
    }

    private void lockTree() {
        jdbcTemplate.execute("lock table sys.org_unit in share row exclusive mode");
    }

    private OrgUnitRow activeUnit(UUID id) {
        OrgUnitRow unit = readUnit(id);
        if (!"ACTIVE".equals(unit.status())) {
            throw new BizException(OrgErrors.UNIT_PARENT_INVALID);
        }
        return unit;
    }

    private OrgUnitRow lockUnit(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, parent_id, path, depth, code, name, short_name, type_code, supervisor_post_id, sort, status, remark, version from sys.org_unit where id = ? for update",
                        (rs, rowNum) -> row(rs),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OrgErrors.UNIT_NOT_FOUND));
    }

    private OrgUnitRow readUnit(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, parent_id, path, depth, code, name, short_name, type_code, supervisor_post_id, sort, status, remark, version from sys.org_unit where id = ?",
                        (rs, rowNum) -> row(rs),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OrgErrors.UNIT_NOT_FOUND));
    }

    private OrgUnitRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new OrgUnitRow(
                rs.getObject("id", UUID.class),
                rs.getObject("parent_id", UUID.class),
                rs.getString("path"),
                rs.getInt("depth"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("short_name"),
                rs.getString("type_code"),
                rs.getObject("supervisor_post_id", UUID.class),
                rs.getInt("sort"),
                rs.getString("status"),
                rs.getString("remark"),
                rs.getLong("version"));
    }

    private OrgUnitView toView(OrgUnitRow row) {
        List<String> tags =
                jdbcTemplate.query(
                        "select tag_code from sys.org_unit_tag where unit_id = ? order by tag_code",
                        (rs, rowNum) -> rs.getString(1),
                        row.id());
        return new OrgUnitView(
                row.id(),
                row.parentId(),
                row.path(),
                row.depth(),
                row.code(),
                row.name(),
                row.shortName(),
                row.typeCode(),
                row.supervisorPostId(),
                row.sort(),
                row.status(),
                row.remark(),
                row.version(),
                tags);
    }

    private Set<String> currentTags(UUID id) {
        return new TreeSet<>(
                jdbcTemplate.query(
                        "select tag_code from sys.org_unit_tag where unit_id = ? order by tag_code",
                        (rs, rowNum) -> rs.getString(1),
                        id));
    }

    private boolean tagAssignedElsewhere(String tagCode, UUID unitId) {
        Boolean exists =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_unit_tag where tag_code = ? and unit_id <> ?)",
                        Boolean.class,
                        tagCode,
                        unitId);
        return Boolean.TRUE.equals(exists);
    }

    private void validateType(String typeCode) {
        Boolean enabled =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_type where code = ? and enabled = true)",
                        Boolean.class,
                        typeCode);
        if (!Boolean.TRUE.equals(enabled)) {
            throw new BizException(OrgErrors.TYPE_NOT_FOUND);
        }
    }

    private void validateSiblingName(UUID parentId, String name, UUID exceptId) {
        Boolean exists =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_unit where parent_id is not distinct from ? and name = ? and status = 'ACTIVE' and (?::uuid is null or id <> ?::uuid))",
                        Boolean.class,
                        parentId,
                        name.strip(),
                        exceptId,
                        exceptId);
        if (Boolean.TRUE.equals(exists)) {
            throw new BizException(OrgErrors.UNIT_NAME_CONFLICT);
        }
    }

    private void validatePath(String path) {
        if (path.length() > MAX_PATH_LENGTH) {
            throw new BizException(OrgErrors.UNIT_PATH_TOO_LONG);
        }
    }

    private void requireVersion(long actual, long expected) {
        if (actual != expected) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
    }

    private Map<String, Object> unitSnapshot(
            UUID parentId, String path, int depth, String code, String name, String typeCode) {
        Map<String, Object> value = new HashMap<>();
        value.put("parentId", parentId);
        value.put("path", path);
        value.put("depth", depth);
        value.put("code", code);
        value.put("name", name.strip());
        value.put("typeCode", typeCode);
        return value;
    }

    private void writeChange(
            UUID unitId,
            String changeType,
            Object before,
            Object after,
            String reason,
            Actor actor,
            OffsetDateTime now) {
        jdbcTemplate.update(
                "insert into sys.org_change_log (id, unit_id, change_type, before_value, after_value, reason, changed_by, changed_at) values (?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?)",
                ids.newId(),
                unitId,
                changeType,
                writeJson(before),
                writeJson(after),
                trimToNull(reason),
                actor.id(),
                now);
    }

    private void audit(String action, UUID unitId, String summary, Object detail, Actor actor) {
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        action,
                        "org",
                        "ORG_UNIT",
                        unitId,
                        actor.id(),
                        actor.name(),
                        summary,
                        detail));
    }

    private void publish(UUID unitId, String changeType, OffsetDateTime changedAt) {
        eventPublisher.publishEvent(new OrgUnitChanged(unitId, changeType, changedAt));
        eventPublisher.publishEvent(new OrgAccessDataChanged(null, changedAt));
    }

    private String writeJson(Object value) {
        try {
            return value == null ? null : objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("组织变更记录序列化失败", exception);
        }
    }

    private Actor currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal user) {
            return new Actor(user.userId(), user.getUsername());
        }
        return new Actor(null, null);
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    public record CreateUnitCommand(
            String name,
            UUID parentId,
            String shortName,
            String typeCode,
            UUID supervisorPostId,
            Integer sort,
            String remark,
            String reason) {}

    public record UpdateUnitCommand(
            long version,
            String name,
            String shortName,
            String typeCode,
            UUID supervisorPostId,
            Integer sort,
            String remark,
            String reason) {}

    public record MoveUnitCommand(long version, UUID parentId, String reason) {}

    public record SetUnitTagsCommand(long version, Set<String> tagCodes, String reason) {
        public SetUnitTagsCommand {
            if (tagCodes == null || tagCodes.stream().anyMatch(Objects::isNull)) {
                throw new BizException(OrgErrors.INVALID_TAG_LIST);
            }
            tagCodes = Set.copyOf(tagCodes);
        }
    }

    public record StatusChangeCommand(long version, String reason) {}

    private record OrgUnitRow(
            UUID id,
            UUID parentId,
            String path,
            int depth,
            String code,
            String name,
            String shortName,
            String typeCode,
            UUID supervisorPostId,
            int sort,
            String status,
            String remark,
            long version) {}

    private record SubtreeRow(UUID id, String path, int depth) {}

    private record TagConfig(String code, boolean uniqueOrganization) {}

    private record Change(String type, Object before, Object after) {}

    private record Actor(UUID id, String name) {}
}
