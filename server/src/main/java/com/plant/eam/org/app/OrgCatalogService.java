package com.plant.eam.org.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgAccessDataChanged;
import com.plant.eam.org.domain.OrgErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrgCatalogService {

    private final JdbcTemplate jdbcTemplate;
    private final Ids ids;
    private final Clock clock;
    private final AuditApi auditApi;
    private final ApplicationEventPublisher eventPublisher;

    public OrgCatalogService(
            JdbcTemplate jdbcTemplate,
            Ids ids,
            Clock clock,
            AuditApi auditApi,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.ids = ids;
        this.clock = clock;
        this.auditApi = auditApi;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    public List<OrgTypeView> types(boolean includeDisabled) {
        return jdbcTemplate.query(
                "select id, code, name, description, sort, enabled, version from sys.org_type where (? = true or enabled = true) order by sort, code",
                (rs, rowNum) ->
                        new OrgTypeView(
                                rs.getObject("id", UUID.class),
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("description"),
                                rs.getInt("sort"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")),
                includeDisabled);
    }

    @Transactional
    public OrgTypeView createType(TypeCommand command) {
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        try {
            jdbcTemplate.update(
                    "insert into sys.org_type (id, created_at, created_by, updated_at, updated_by, version, code, name, description, sort, enabled) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?)",
                    id,
                    now,
                    actor.id(),
                    now,
                    actor.id(),
                    command.code(),
                    command.name().strip(),
                    trim(command.description()),
                    valueOrZero(command.sort()),
                    valueOrTrue(command.enabled()));
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.CODE_DUPLICATE);
        }
        audit("org.type.create", "新建组织类型", "ORG_TYPE", id, Map.of("code", command.code()));
        return type(id);
    }

    @Transactional
    public OrgTypeView updateType(UUID id, long version, TypeCommand command) {
        requireExists(
                "select exists (select 1 from sys.org_type where id = ?)",
                id,
                OrgErrors.TYPE_NOT_FOUND);
        String currentCode =
                jdbcTemplate.queryForObject(
                        "select code from sys.org_type where id = ?", String.class, id);
        if ((!valueOrTrue(command.enabled()) || !currentCode.equals(command.code()))
                && exists(
                        "select exists (select 1 from sys.org_unit where type_code = ?)",
                        currentCode)) {
            throw new BizException(OrgErrors.TYPE_IN_USE);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        int updated;
        try {
            updated =
                    jdbcTemplate.update(
                            "update sys.org_type set code = ?, name = ?, description = ?, sort = ?, enabled = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                            command.code(),
                            command.name().strip(),
                            trim(command.description()),
                            valueOrZero(command.sort()),
                            valueOrTrue(command.enabled()),
                            now,
                            actor.id(),
                            id,
                            version);
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.CODE_DUPLICATE);
        }
        requireUpdated(updated);
        audit("org.type.update", "修改组织类型", "ORG_TYPE", id, Map.of("code", command.code()));
        return type(id);
    }

    @Transactional(readOnly = true)
    public List<OrgTagView> tags(boolean includeDisabled) {
        return jdbcTemplate.query(
                "select id, code, name, description, unique_organization, enabled, version from sys.org_tag where (? = true or enabled = true) order by code",
                (rs, rowNum) ->
                        new OrgTagView(
                                rs.getObject("id", UUID.class),
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("description"),
                                rs.getBoolean("unique_organization"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")),
                includeDisabled);
    }

    @Transactional
    public OrgTagView createTag(TagCommand command) {
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        try {
            jdbcTemplate.update(
                    "insert into sys.org_tag (id, created_at, created_by, updated_at, updated_by, version, code, name, description, unique_organization, enabled) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?)",
                    id,
                    now,
                    actor.id(),
                    now,
                    actor.id(),
                    command.code(),
                    command.name().strip(),
                    trim(command.description()),
                    valueOrFalse(command.uniqueOrganization()),
                    valueOrTrue(command.enabled()));
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.CODE_DUPLICATE);
        }
        audit("org.tag.create", "新建组织标签", "ORG_TAG", id, Map.of("code", command.code()));
        return tag(id);
    }

    @Transactional
    public OrgTagView updateTag(UUID id, long version, TagCommand command) {
        requireExists(
                "select exists (select 1 from sys.org_tag where id = ?)",
                id,
                OrgErrors.TAG_NOT_FOUND);
        String currentCode =
                jdbcTemplate.queryForObject(
                        "select code from sys.org_tag where id = ?", String.class, id);
        if (!currentCode.equals(command.code())
                && count(
                                "select count(*) from sys.org_unit_tag where tag_code = (select code from sys.org_tag where id = ?)",
                                id)
                        > 0) {
            throw new BizException(OrgErrors.TAG_IN_USE);
        }
        if (valueOrFalse(command.uniqueOrganization())
                && count(
                                "select count(distinct unit_id) from sys.org_unit_tag where tag_code = (select code from sys.org_tag where id = ?)",
                                id)
                        > 1) {
            throw new BizException(OrgErrors.TAG_UNIQUE_CONFLICT);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        int updated;
        try {
            updated =
                    jdbcTemplate.update(
                            "update sys.org_tag set code = ?, name = ?, description = ?, unique_organization = ?, enabled = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                            command.code(),
                            command.name().strip(),
                            trim(command.description()),
                            valueOrFalse(command.uniqueOrganization()),
                            valueOrTrue(command.enabled()),
                            now,
                            actor.id(),
                            id,
                            version);
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.CODE_DUPLICATE);
        }
        requireUpdated(updated);
        audit("org.tag.update", "修改组织标签", "ORG_TAG", id, Map.of("code", command.code()));
        return tag(id);
    }

    @Transactional(readOnly = true)
    public List<OrgDutyView> duties(boolean includeDisabled) {
        return jdbcTemplate.query(
                "select id, code, name, rank, description, enabled, version from sys.org_duty where (? = true or enabled = true) order by rank desc, code",
                (rs, rowNum) ->
                        new OrgDutyView(
                                rs.getObject("id", UUID.class),
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getInt("rank"),
                                rs.getString("description"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")),
                includeDisabled);
    }

    @Transactional
    public OrgDutyView createDuty(DutyCommand command) {
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        try {
            jdbcTemplate.update(
                    "insert into sys.org_duty (id, created_at, created_by, updated_at, updated_by, version, code, name, rank, description, enabled) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?)",
                    id,
                    now,
                    actor.id(),
                    now,
                    actor.id(),
                    command.code(),
                    command.name().strip(),
                    command.rank(),
                    trim(command.description()),
                    valueOrTrue(command.enabled()));
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.CODE_DUPLICATE);
        }
        audit("org.duty.create", "新建职务", "ORG_DUTY", id, Map.of("code", command.code()));
        return duty(id);
    }

    @Transactional
    public OrgDutyView updateDuty(UUID id, long version, DutyCommand command) {
        requireExists(
                "select exists (select 1 from sys.org_duty where id = ?)",
                id,
                OrgErrors.DUTY_NOT_FOUND);
        String currentCode =
                jdbcTemplate.queryForObject(
                        "select code from sys.org_duty where id = ?", String.class, id);
        if (!currentCode.equals(command.code())
                && count(
                                "select count(*) from sys.org_post where duty_code = (select code from sys.org_duty where id = ?)",
                                id)
                        > 0) {
            throw new BizException(OrgErrors.DUTY_IN_USE);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        int updated;
        try {
            updated =
                    jdbcTemplate.update(
                            "update sys.org_duty set code = ?, name = ?, rank = ?, description = ?, enabled = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                            command.code(),
                            command.name().strip(),
                            command.rank(),
                            trim(command.description()),
                            valueOrTrue(command.enabled()),
                            now,
                            actor.id(),
                            id,
                            version);
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.CODE_DUPLICATE);
        }
        requireUpdated(updated);
        audit("org.duty.update", "修改职务", "ORG_DUTY", id, Map.of("code", command.code()));
        return duty(id);
    }

    @Transactional(readOnly = true)
    public List<OrgPostView> posts(UUID orgUnitId, boolean includeDisabled) {
        return jdbcTemplate.query(
                "select id, code, name, org_unit_id, duty_code, description, sort, enabled, version from sys.org_post where (?::uuid is null or org_unit_id = ?::uuid) and (? = true or enabled = true) order by org_unit_id, sort, code",
                (rs, rowNum) -> postRow(rs),
                orgUnitId,
                orgUnitId,
                includeDisabled);
    }

    @Transactional
    public OrgPostView createPost(PostCommand command) {
        validatePostReferences(command.orgUnitId(), command.dutyCode());
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        try {
            jdbcTemplate.update(
                    "insert into sys.org_post (id, created_at, created_by, updated_at, updated_by, version, code, name, org_unit_id, duty_code, description, sort, enabled) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?)",
                    id,
                    now,
                    actor.id(),
                    now,
                    actor.id(),
                    command.code(),
                    command.name().strip(),
                    command.orgUnitId(),
                    command.dutyCode(),
                    trim(command.description()),
                    valueOrZero(command.sort()),
                    valueOrTrue(command.enabled()));
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.CODE_DUPLICATE);
        }
        audit("org.post.create", "新建岗位", "ORG_POST", id, Map.of("code", command.code()));
        return post(id);
    }

    @Transactional
    public OrgPostView updatePost(UUID id, long version, PostCommand command) {
        requireExists(
                "select exists (select 1 from sys.org_post where id = ?)",
                id,
                OrgErrors.POST_NOT_FOUND);
        OrgPostView current = post(id);
        validatePostReferences(command.orgUnitId(), command.dutyCode());
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        int updated;
        try {
            updated =
                    jdbcTemplate.update(
                            "update sys.org_post set code = ?, name = ?, org_unit_id = ?, duty_code = ?, description = ?, sort = ?, enabled = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                            command.code(),
                            command.name().strip(),
                            command.orgUnitId(),
                            command.dutyCode(),
                            trim(command.description()),
                            valueOrZero(command.sort()),
                            valueOrTrue(command.enabled()),
                            now,
                            actor.id(),
                            id,
                            version);
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.CODE_DUPLICATE);
        }
        requireUpdated(updated);
        audit("org.post.update", "修改岗位", "ORG_POST", id, Map.of("code", command.code()));
        if (current.enabled() != valueOrTrue(command.enabled())
                || !current.orgUnitId().equals(command.orgUnitId())) {
            eventPublisher.publishEvent(new OrgAccessDataChanged(null, now));
        }
        return post(id);
    }

    private OrgTypeView type(UUID id) {
        return jdbcTemplate.queryForObject(
                "select id, code, name, description, sort, enabled, version from sys.org_type where id = ?",
                (rs, rowNum) ->
                        new OrgTypeView(
                                rs.getObject("id", UUID.class),
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("description"),
                                rs.getInt("sort"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")),
                id);
    }

    private OrgTagView tag(UUID id) {
        return jdbcTemplate.queryForObject(
                "select id, code, name, description, unique_organization, enabled, version from sys.org_tag where id = ?",
                (rs, rowNum) ->
                        new OrgTagView(
                                rs.getObject("id", UUID.class),
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("description"),
                                rs.getBoolean("unique_organization"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")),
                id);
    }

    private OrgDutyView duty(UUID id) {
        return jdbcTemplate.queryForObject(
                "select id, code, name, rank, description, enabled, version from sys.org_duty where id = ?",
                (rs, rowNum) ->
                        new OrgDutyView(
                                rs.getObject("id", UUID.class),
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getInt("rank"),
                                rs.getString("description"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")),
                id);
    }

    private OrgPostView post(UUID id) {
        return jdbcTemplate.queryForObject(
                "select id, code, name, org_unit_id, duty_code, description, sort, enabled, version from sys.org_post where id = ?",
                (rs, rowNum) -> postRow(rs),
                id);
    }

    private OrgPostView postRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new OrgPostView(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getObject("org_unit_id", UUID.class),
                rs.getString("duty_code"),
                rs.getString("description"),
                rs.getInt("sort"),
                rs.getBoolean("enabled"),
                rs.getLong("version"));
    }

    private void validatePostReferences(UUID orgUnitId, String dutyCode) {
        Boolean activeUnit =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_unit where id = ? and status = 'ACTIVE')",
                        Boolean.class,
                        orgUnitId);
        if (!Boolean.TRUE.equals(activeUnit)) {
            throw new BizException(OrgErrors.UNIT_NOT_FOUND);
        }
        if (dutyCode != null
                && !Boolean.TRUE.equals(
                        jdbcTemplate.queryForObject(
                                "select exists (select 1 from sys.org_duty where code = ? and enabled = true)",
                                Boolean.class,
                                dutyCode))) {
            throw new BizException(OrgErrors.DUTY_NOT_FOUND);
        }
    }

    private boolean exists(String sql, Object value) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(sql, Boolean.class, value));
    }

    private long count(String sql, Object value) {
        Long result = jdbcTemplate.queryForObject(sql, Long.class, value);
        return result == null ? 0 : result;
    }

    private void requireExists(String sql, UUID id, OrgErrors error) {
        if (!exists(sql, id)) {
            throw new BizException(error);
        }
    }

    private void requireUpdated(int updated) {
        if (updated != 1) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
    }

    private void audit(String action, String summary, String docType, UUID id, Object detail) {
        Actor actor = currentActor();
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        action,
                        "org",
                        docType,
                        id,
                        actor.id(),
                        actor.name(),
                        summary,
                        detail));
    }

    private Actor currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal user) {
            return new Actor(user.userId(), user.getUsername());
        }
        return new Actor(null, null);
    }

    private String trim(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private int valueOrZero(Integer value) {
        return value == null ? 0 : value;
    }

    private boolean valueOrTrue(Boolean value) {
        return value == null || value;
    }

    private boolean valueOrFalse(Boolean value) {
        return value != null && value;
    }

    public record TypeCommand(
            String code, String name, String description, Integer sort, Boolean enabled) {}

    public record TagCommand(
            String code,
            String name,
            String description,
            Boolean uniqueOrganization,
            Boolean enabled) {}

    public record DutyCommand(
            String code, String name, int rank, String description, Boolean enabled) {}

    public record PostCommand(
            String code,
            String name,
            UUID orgUnitId,
            String dutyCode,
            String description,
            Integer sort,
            Boolean enabled) {}

    public record OrgTypeView(
            UUID id,
            String code,
            String name,
            String description,
            int sort,
            boolean enabled,
            long version) {}

    public record OrgTagView(
            UUID id,
            String code,
            String name,
            String description,
            boolean uniqueOrganization,
            boolean enabled,
            long version) {}

    public record OrgDutyView(
            UUID id,
            String code,
            String name,
            int rank,
            String description,
            boolean enabled,
            long version) {}

    public record OrgPostView(
            UUID id,
            String code,
            String name,
            UUID orgUnitId,
            String dutyCode,
            String description,
            int sort,
            boolean enabled,
            long version) {}

    private record Actor(UUID id, String name) {}
}
