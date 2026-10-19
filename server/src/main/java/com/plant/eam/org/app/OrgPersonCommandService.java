package com.plant.eam.org.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.DataScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgAccessDataChanged;
import com.plant.eam.org.api.OrgPersonLeft;
import com.plant.eam.org.domain.OrgErrors;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrgPersonCommandService {

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;
    private final Clock clock;
    private final AuditApi auditApi;
    private final ApplicationEventPublisher eventPublisher;

    public OrgPersonCommandService(
            JdbcTemplate jdbcTemplate,
            Clock clock,
            AuditApi auditApi,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.clock = clock;
        this.auditApi = auditApi;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    @DataScope(docType = "ORG_PERSON", writeAccess = true)
    public void leave(UUID personId, LeaveCommand command, ScopeFilter scopeFilter) {
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            throw new BizException(OrgErrors.PERSON_NOT_FOUND);
        }
        String sql =
                scopeFilter.allOrganizations()
                        ? "select id, org_unit_id, status, version from sys.org_person where id = :personId for update"
                        : "select id, org_unit_id, status, version from sys.org_person where id = :personId and org_unit_id in (:orgIds) for update";
        MapSqlParameterSource parameters = new MapSqlParameterSource("personId", personId);
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        PersonState person =
                namedJdbcTemplate
                        .query(
                                sql,
                                parameters,
                                (rs, rowNum) ->
                                        new PersonState(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("org_unit_id", UUID.class),
                                                rs.getString("status"),
                                                rs.getLong("version")))
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(OrgErrors.PERSON_NOT_FOUND));
        if (person.version() != command.version()) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        if (!"ACTIVE".equals(person.status())) {
            throw new BizException(OrgErrors.PERSON_LEFT);
        }

        Actor actor = currentActor();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update sys.org_person set status = 'LEFT', left_date = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'ACTIVE' and version = ?",
                        command.leftDate(),
                        now,
                        actor.id(),
                        personId,
                        command.version());
        if (updated != 1) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        jdbcTemplate.update(
                "update sys.org_person_qualification set status = 'REVOKED', revoked_reason = '人员离职', updated_at = ?, updated_by = ?, version = version + 1 where person_id = ? and status = 'VALID'",
                now,
                actor.id(),
                personId);
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "org.person.leave",
                        "org",
                        "ORG_PERSON",
                        personId,
                        actor.id(),
                        actor.name(),
                        "办理人员离职",
                        Map.of("leftDate", command.leftDate())));
        eventPublisher.publishEvent(
                new OrgPersonLeft(personId, person.orgUnitId(), command.leftDate(), actor.id()));
        eventPublisher.publishEvent(new OrgAccessDataChanged(personId, now));
    }

    private Actor currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal user) {
            return new Actor(user.userId(), user.getUsername());
        }
        return new Actor(null, null);
    }

    public record LeaveCommand(long version, LocalDate leftDate, String reason) {}

    private record PersonState(UUID id, UUID orgUnitId, String status, long version) {}

    private record Actor(UUID id, String name) {}
}
