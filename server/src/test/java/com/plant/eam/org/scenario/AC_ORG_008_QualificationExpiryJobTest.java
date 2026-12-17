package com.plant.eam.org.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.plant.eam.org.api.OrgQualificationExpiring;
import com.plant.eam.org.app.OrgQualificationExpiryService;
import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@DemoIntegrationTest
@RecordApplicationEvents
@Import(AC_ORG_008_QualificationExpiryJobTest.FixedBusinessTime.class)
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
        assertEquals(LocalDate.of(2026, 10, 1), today);
        UUID person = operator.personId();
        UUID expiredId =
                insertQualification(person, typeCode, today.minusYears(1), today.minusDays(1));
        UUID expiringId =
                insertQualification(person, typeCode, today.minusYears(1), today.plusDays(2));
        UUID activeTodayId = insertQualification(person, typeCode, today, today);
        UUID windowEndId =
                insertQualification(person, typeCode, today.minusDays(1), today.plusDays(5));
        UUID futureId = insertQualification(person, typeCode, today.plusDays(1), today.plusDays(2));
        UUID outsideWindowId =
                insertQualification(person, typeCode, today.minusDays(1), today.plusDays(6));

        OrgQualificationExpiryService.RunResult result = expiryService.runDailyCheck();

        assertEquals(1, result.expiredCount());
        assertEquals(3, result.reminderCount());
        assertEquals("EXPIRED", status(expiredId));
        assertEquals("VALID", status(expiringId));
        assertEquals("VALID", status(activeTodayId));
        assertEquals("VALID", status(futureId));
        assertEquals(
                1,
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.aud_log where doc_id = ? and action = 'org.qualification.expire'",
                        Integer.class,
                        expiredId));
        List<OrgQualificationExpiring> reminders =
                applicationEvents.stream(OrgQualificationExpiring.class)
                        .filter(event -> event.qualificationTypeCode().equals(typeCode))
                        .toList();
        assertThat(reminders)
                .extracting(OrgQualificationExpiring::qualificationId)
                .containsExactly(activeTodayId, expiringId, windowEndId)
                .doesNotContain(expiredId, futureId, outsideWindowId);
        assertThat(reminders)
                .extracting(OrgQualificationExpiring::validTo)
                .containsExactly(today, today.plusDays(2), today.plusDays(5));
    }

    private UUID insertQualification(
            UUID personId, String typeCode, LocalDate validFrom, LocalDate validTo) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.org_person_qualification (id, person_id, qual_type_code, valid_from, valid_to, status) values (?, ?, ?, ?, ?, 'VALID')",
                id,
                personId,
                typeCode,
                validFrom,
                validTo);
        return id;
    }

    private String status(UUID qualificationId) {
        return jdbcTemplate.queryForObject(
                "select status from sys.org_person_qualification where id = ?",
                String.class,
                qualificationId);
    }

    @TestConfiguration
    static class FixedBusinessTime {
        @Bean
        @Primary
        Clock qualificationTestClock() {
            return Clock.fixed(Instant.parse("2026-09-30T17:00:00Z"), ZoneOffset.UTC);
        }
    }
}
