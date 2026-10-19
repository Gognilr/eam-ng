package com.plant.eam.org.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.DataScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgAccessDataChanged;
import com.plant.eam.org.domain.OrgErrors;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrgPersonPostService {

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;
    private final Ids ids;
    private final Clock clock;
    private final AuditApi auditApi;
    private final ApplicationEventPublisher eventPublisher;

    public OrgPersonPostService(
            JdbcTemplate jdbcTemplate,
            Ids ids,
            Clock clock,
            AuditApi auditApi,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.ids = ids;
        this.clock = clock;
        this.auditApi = auditApi;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    @DataScope(docType = "ORG_PERSON_POST")
    public List<PersonPostView> list(UUID personId, ScopeFilter scopeFilter) {
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            return List.of();
        }
        String sql =
                scopeFilter.allOrganizations()
                        ? "select pp.id, pp.person_id, pp.post_id, pp.primary_post, pp.start_date, pp.end_date, pp.version from sys.org_person_post pp where (cast(:personId as uuid) is null or pp.person_id = cast(:personId as uuid)) order by pp.person_id, pp.start_date desc, pp.post_id"
                        : "select pp.id, pp.person_id, pp.post_id, pp.primary_post, pp.start_date, pp.end_date, pp.version from sys.org_person_post pp join sys.org_person p on p.id = pp.person_id where p.org_unit_id in (:orgIds) and (cast(:personId as uuid) is null or pp.person_id = cast(:personId as uuid)) order by pp.person_id, pp.start_date desc, pp.post_id";
        MapSqlParameterSource parameters = new MapSqlParameterSource("personId", personId);
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        return namedJdbcTemplate.query(
                sql,
                parameters,
                (rs, rowNum) ->
                        new PersonPostView(
                                rs.getObject("id", UUID.class),
                                rs.getObject("person_id", UUID.class),
                                rs.getObject("post_id", UUID.class),
                                rs.getBoolean("primary_post"),
                                rs.getObject("start_date", LocalDate.class),
                                rs.getObject("end_date", LocalDate.class),
                                rs.getLong("version")));
    }

    @Transactional
    @DataScope(docType = "ORG_PERSON_POST", writeAccess = true)
    public PersonPostView create(PersonPostCommand command, ScopeFilter scopeFilter) {
        validate(command, null, scopeFilter);
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        try {
            jdbcTemplate.update(
                    "insert into sys.org_person_post (id, created_at, created_by, updated_at, updated_by, version, person_id, post_id, primary_post, start_date, end_date) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?)",
                    id,
                    now,
                    actor.id(),
                    now,
                    actor.id(),
                    command.personId(),
                    command.postId(),
                    command.primaryPost(),
                    command.startDate(),
                    command.endDate());
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.PRIMARY_POST_CONFLICT);
        }
        audit("org.person-post.create", "新增人员任职", id, command, actor);
        eventPublisher.publishEvent(new OrgAccessDataChanged(command.personId(), now));
        return find(id);
    }

    @Transactional
    @DataScope(docType = "ORG_PERSON_POST", writeAccess = true)
    public PersonPostView update(
            UUID id, long version, PersonPostCommand command, ScopeFilter scopeFilter) {
        PersonPostView current = lock(id, scopeFilter);
        if (current.version() != version) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
        validate(command, id, scopeFilter);
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        int updated =
                jdbcTemplate.update(
                        "update sys.org_person_post set person_id = ?, post_id = ?, primary_post = ?, start_date = ?, end_date = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                        command.personId(),
                        command.postId(),
                        command.primaryPost(),
                        command.startDate(),
                        command.endDate(),
                        now,
                        actor.id(),
                        id,
                        version);
        if (updated != 1) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
        audit("org.person-post.update", "修改人员任职", id, command, actor);
        eventPublisher.publishEvent(new OrgAccessDataChanged(current.personId(), now));
        return find(id);
    }

    private void validate(PersonPostCommand command, UUID exceptId, ScopeFilter scopeFilter) {
        if (command.endDate() != null && command.endDate().isBefore(command.startDate())) {
            throw new BizException(OrgErrors.DATE_RANGE_INVALID);
        }
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            throw new BizException(OrgErrors.PERSON_NOT_FOUND);
        }
        String personSql =
                scopeFilter.allOrganizations()
                        ? "select id, org_unit_id, status from sys.org_person where id = :personId for update"
                        : "select id, org_unit_id, status from sys.org_person where id = :personId and org_unit_id in (:orgIds) for update";
        MapSqlParameterSource personParameters =
                new MapSqlParameterSource("personId", command.personId());
        if (!scopeFilter.allOrganizations()) {
            personParameters.addValue("orgIds", scopeFilter.orgIds());
        }
        PersonState person =
                namedJdbcTemplate
                        .query(
                                personSql,
                                personParameters,
                                (rs, rowNum) ->
                                        new PersonState(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("org_unit_id", UUID.class),
                                                rs.getString("status")))
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(OrgErrors.PERSON_NOT_FOUND));
        if (!"ACTIVE".equals(person.status())) {
            throw new BizException(OrgErrors.PERSON_LEFT);
        }
        if (!scopeFilter.includes(person.orgUnitId())) {
            throw new BizException(OrgErrors.PERSON_NOT_FOUND);
        }
        Boolean enabledPost =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_post post join sys.org_unit unit on unit.id = post.org_unit_id where post.id = ? and post.enabled = true and unit.status = 'ACTIVE')",
                        Boolean.class,
                        command.postId());
        if (!Boolean.TRUE.equals(enabledPost)) {
            throw new BizException(OrgErrors.POST_NOT_FOUND);
        }
        if (command.primaryPost() && primaryConflict(command, exceptId)) {
            throw new BizException(OrgErrors.PRIMARY_POST_CONFLICT);
        }
    }

    private boolean primaryConflict(PersonPostCommand command, UUID exceptId) {
        Boolean conflict =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_person_post current where current.person_id = ? and current.primary_post = true and (current.end_date is null or current.end_date >= ?::date) and (?::date is null or current.start_date <= ?::date) and (?::uuid is null or current.id <> ?::uuid))",
                        Boolean.class,
                        command.personId(),
                        command.startDate(),
                        command.endDate(),
                        command.endDate(),
                        exceptId,
                        exceptId);
        return Boolean.TRUE.equals(conflict);
    }

    private PersonPostView find(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, person_id, post_id, primary_post, start_date, end_date, version from sys.org_person_post where id = ?",
                        (rs, rowNum) ->
                                new PersonPostView(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getObject("post_id", UUID.class),
                                        rs.getBoolean("primary_post"),
                                        rs.getObject("start_date", LocalDate.class),
                                        rs.getObject("end_date", LocalDate.class),
                                        rs.getLong("version")),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OrgErrors.PERSON_POST_NOT_FOUND));
    }

    private PersonPostView lock(UUID id, ScopeFilter scopeFilter) {
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            throw new BizException(OrgErrors.PERSON_POST_NOT_FOUND);
        }
        String sql =
                scopeFilter.allOrganizations()
                        ? "select pp.id, pp.person_id, pp.post_id, pp.primary_post, pp.start_date, pp.end_date, pp.version from sys.org_person_post pp where pp.id = :id for update"
                        : "select pp.id, pp.person_id, pp.post_id, pp.primary_post, pp.start_date, pp.end_date, pp.version from sys.org_person_post pp join sys.org_person p on p.id = pp.person_id where pp.id = :id and p.org_unit_id in (:orgIds) for update of pp, p";
        MapSqlParameterSource parameters = new MapSqlParameterSource("id", id);
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        return namedJdbcTemplate
                .query(
                        sql,
                        parameters,
                        (rs, rowNum) ->
                                new PersonPostView(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getObject("post_id", UUID.class),
                                        rs.getBoolean("primary_post"),
                                        rs.getObject("start_date", LocalDate.class),
                                        rs.getObject("end_date", LocalDate.class),
                                        rs.getLong("version")))
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OrgErrors.PERSON_POST_NOT_FOUND));
    }

    private void audit(
            String action, String summary, UUID id, PersonPostCommand detail, Actor actor) {
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        action,
                        "org",
                        "ORG_PERSON_POST",
                        id,
                        actor.id(),
                        actor.name(),
                        summary,
                        Map.of(
                                "personId", detail.personId(),
                                "postId", detail.postId(),
                                "primaryPost", detail.primaryPost())));
    }

    private Actor currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal user) {
            return new Actor(user.userId(), user.getUsername());
        }
        return new Actor(null, null);
    }

    public record PersonPostCommand(
            UUID personId,
            UUID postId,
            boolean primaryPost,
            LocalDate startDate,
            LocalDate endDate) {}

    public record PersonPostView(
            UUID id,
            UUID personId,
            UUID postId,
            boolean primaryPost,
            LocalDate startDate,
            LocalDate endDate,
            long version) {}

    private record PersonState(UUID id, UUID orgUnitId, String status) {}

    private record Actor(UUID id, String name) {}
}
