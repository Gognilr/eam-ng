package com.plant.eam.org.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgQualificationExpiring;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Performs the daily qualification-expiry check defined by P1 section 9. */
@Service
public class OrgQualificationExpiryService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final AuditApi auditApi;
    private final ApplicationEventPublisher eventPublisher;

    public OrgQualificationExpiryService(
            JdbcTemplate jdbcTemplate,
            Clock clock,
            AuditApi auditApi,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.auditApi = auditApi;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public RunResult runDailyCheck() {
        LocalDate today = LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE);
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<QualificationRow> expired =
                jdbcTemplate.query(
                        "select id, person_id, qual_type_code, valid_to from sys.org_person_qualification where status = 'VALID' and valid_to < ? order by valid_to, id for update",
                        (rs, rowNum) ->
                                new QualificationRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getString("qual_type_code"),
                                        rs.getObject("valid_to", LocalDate.class)),
                        today);
        int expiredCount = 0;
        for (QualificationRow qualification : expired) {
            int updated =
                    jdbcTemplate.update(
                            "update sys.org_person_qualification set status = 'EXPIRED', updated_at = ?, updated_by = null, version = version + 1 where id = ? and status = 'VALID' and valid_to < ?",
                            now,
                            qualification.id(),
                            today);
            if (updated == 1) {
                expiredCount++;
                auditExpiry(qualification, now);
            }
        }

        List<OrgQualificationExpiring> reminders =
                jdbcTemplate.query(
                        "select q.id, q.person_id, q.qual_type_code, q.valid_to from sys.org_person_qualification q join sys.org_qualification_type t on t.code = q.qual_type_code where q.status = 'VALID' and q.valid_from <= ? and q.valid_to >= ? and q.valid_to <= (? + t.remind_days) order by q.valid_to, q.id",
                        (rs, rowNum) ->
                                new OrgQualificationExpiring(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getString("qual_type_code"),
                                        rs.getObject("valid_to", LocalDate.class)),
                        today,
                        today,
                        today);
        publishAfterCommit(reminders);
        return new RunResult(expiredCount, reminders.size());
    }

    private void auditExpiry(QualificationRow qualification, OffsetDateTime now) {
        Actor actor = currentActor();
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "org.qualification.expire",
                        "org",
                        "ORG_PERSON_QUALIFICATION",
                        qualification.id(),
                        actor.id(),
                        actor.name(),
                        "人员资格授权已过期",
                        Map.of(
                                "personId", qualification.personId(),
                                "typeCode", qualification.typeCode(),
                                "validTo", qualification.validTo().toString(),
                                "checkedAt", now.toString())));
    }

    private void publishAfterCommit(List<OrgQualificationExpiring> reminders) {
        if (reminders.isEmpty()) {
            return;
        }
        List<OrgQualificationExpiring> immutableReminders = List.copyOf(reminders);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        immutableReminders.forEach(eventPublisher::publishEvent);
                    }
                });
    }

    private Actor currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal user) {
            return new Actor(user.userId(), user.getUsername());
        }
        return new Actor(null, null);
    }

    public record RunResult(int expiredCount, int reminderCount) {}

    private record QualificationRow(UUID id, UUID personId, String typeCode, LocalDate validTo) {}

    private record Actor(UUID id, String name) {}
}
