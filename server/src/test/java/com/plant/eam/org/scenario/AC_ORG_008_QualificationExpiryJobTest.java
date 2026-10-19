package com.plant.eam.org.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.plant.eam.org.api.OrgQualificationExpiring;
import com.plant.eam.org.app.OrgQualificationExpiryService;
import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@DemoIntegrationTest
@RecordApplicationEvents
@DisplayName("AC-ORG-008 资格到期任务")
class AC_ORG_008_QualificationExpiryJobTest extends OrgApiScenarioSupport {

    @Autowired private OrgQualificationExpiryService expiryService;
    @Autowired private ApplicationEvents applicationEvents;

    @Test
    void expiresPastQualificationsAndPublishesReminderWindowEvents() {
        OrgOperator operator = createOrgOperator();
        String typeCode = code();
        jdbcTemplate.update(
                "insert into sys.org_qualification_type (id, code, name, category, scope_kind, remind_days, requires_attachment, enabled) values (?, ?, ?, 'CERT', 'NONE', 5, false, true)",
                UUID.randomUUID(),
                typeCode,
                "到期任务验收类型");

        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        UUID expiredId = UUID.randomUUID();
        UUID expiringId = UUID.randomUUID();
        insertQualification(operator.personId(), typeCode, expiredId, today.minusDays(1));
        insertQualification(operator.personId(), typeCode, expiringId, today.plusDays(2));

        OrgQualificationExpiryService.RunResult result = expiryService.runDailyCheck();

        assertEquals(1, result.expiredCount());
        assertEquals(1, result.reminderCount());
        assertEquals("EXPIRED", status(expiredId));
        assertEquals("VALID", status(expiringId));
        assertEquals(
                1,
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.aud_log where doc_id = ? and action = 'org.qualification.expire'",
                        Integer.class,
                        expiredId));
        List<OrgQualificationExpiring> reminders =
                applicationEvents.stream(OrgQualificationExpiring.class)
                        .filter(event -> event.qualificationId().equals(expiringId))
                        .toList();
        assertEquals(1, reminders.size());
        assertEquals(today.plusDays(2), reminders.getFirst().validTo());
        assertTrue(
                reminders.stream().noneMatch(event -> event.qualificationId().equals(expiredId)));
    }

    private void insertQualification(UUID personId, String typeCode, UUID id, LocalDate validTo) {
        jdbcTemplate.update(
                "insert into sys.org_person_qualification (id, person_id, qual_type_code, valid_from, valid_to, status) values (?, ?, ?, ?, ?, 'VALID')",
                id,
                personId,
                typeCode,
                validTo.minusYears(1),
                validTo);
    }

    private String status(UUID qualificationId) {
        return jdbcTemplate.queryForObject(
                "select status from sys.org_person_qualification where id = ?",
                String.class,
                qualificationId);
    }
}
