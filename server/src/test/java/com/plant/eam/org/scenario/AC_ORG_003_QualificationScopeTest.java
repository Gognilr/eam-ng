package com.plant.eam.org.scenario;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.plant.eam.org.api.QualificationApi;
import com.plant.eam.org.support.OrgScenarioSupport;
import com.plant.eam.support.DemoProductionTest;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DemoProductionTest
@DisplayName("AC-ORG-003 资格范围和有效期决定人员是否可选")
class AC_ORG_003_QualificationScopeTest extends OrgScenarioSupport {

    @Autowired private QualificationApi qualificationApi;
    @Autowired private Clock clock;

    @Test
    void specialtyQualificationRequiresMatchingSpecialtyAndDate() {
        String typeCode = code();
        String empNo = code();
        String specialty = code();
        UUID unitId = createUnit();
        UUID personId = UUID.randomUUID();
        UUID qualificationId = UUID.randomUUID();
        LocalDate today = LocalDate.now(clock);
        jdbcTemplate.update(
                "insert into sys.org_person (id, emp_no, name, org_unit_id, specialty_codes) values (?, ?, ?, ?, ARRAY[?]::varchar[])",
                personId,
                empNo,
                "人员-" + empNo,
                unitId,
                specialty);
        jdbcTemplate.update(
                "insert into sys.org_qualification_type (code, name, category, scope_kind) values (?, ?, 'ROLE', 'SPECIALTY')",
                typeCode,
                typeCode);
        jdbcTemplate.update(
                "insert into sys.org_person_qualification (id, person_id, qual_type_code, scope_specialty_codes, valid_from, valid_to) values (?, ?, ?, ARRAY[?]::varchar[], ?, ?)",
                qualificationId,
                personId,
                typeCode,
                specialty,
                today.minusDays(1),
                today.plusDays(1));

        assertFalse(qualificationApi.isValid(personId, typeCode, today, null));
        assertTrue(qualificationApi.isValid(personId, typeCode, today, null, specialty));
        assertFalse(qualificationApi.isValid(personId, typeCode, today, null, code()));
        assertTrue(
                qualificationApi.qualifiedPersons(typeCode, null, today, specialty).stream()
                        .anyMatch(person -> person.id().equals(personId)));
        assertFalse(
                qualificationApi.qualifiedPersons(typeCode, null, today, code()).stream()
                        .anyMatch(person -> person.id().equals(personId)));
    }

    private UUID createUnit() {
        String typeCode = code();
        String unitCode = code();
        addOrgTypeWithCode(typeCode);
        UUID unitId = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.org_unit (id, path, depth, code, name, type_code) values (?, ?, 1, ?, ?, ?)",
                unitId,
                "/" + unitId + "/",
                unitCode,
                "单位-" + unitCode,
                typeCode);
        return unitId;
    }

    private void addOrgTypeWithCode(String typeCode) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)",
                id,
                typeCode,
                typeCode);
    }
}
