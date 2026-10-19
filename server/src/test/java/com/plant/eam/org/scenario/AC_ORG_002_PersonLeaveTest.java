package com.plant.eam.org.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.org.support.OrgScenarioSupport;
import com.plant.eam.support.DemoProductionTest;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@DemoProductionTest
@DisplayName("AC-ORG-002 人员离职停用账号、退出会话并失效资格")
class AC_ORG_002_PersonLeaveTest extends OrgScenarioSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private Clock clock;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void leaveDisablesLinkedAccountAndRevokesQualifications() throws Exception {
        String typeCode = code();
        String qualificationTypeCode = code();
        String empNo = code();
        String username = code();
        addOrgType(typeCode, typeCode);
        UUID unitId = createUnit(typeCode);
        UUID personId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID operatorPersonId = UUID.randomUUID();
        UUID operatorUserId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        String operatorUsername = code().toLowerCase();
        String operatorPassword = "Test-" + code() + "-1a!";
        UUID qualificationId = UUID.randomUUID();
        LocalDate today = LocalDate.now(clock);
        jdbcTemplate.update(
                "insert into sys.org_person (id, emp_no, name, org_unit_id) values (?, ?, ?, ?)",
                personId,
                empNo,
                "人员-" + empNo,
                unitId);
        jdbcTemplate.update(
                "insert into sys.iam_user (id, username, person_id, status) values (?, ?, ?, 'ACTIVE')",
                userId,
                username,
                personId);
        jdbcTemplate.update(
                "insert into sys.org_person (id, emp_no, name, org_unit_id) values (?, ?, ?, ?)",
                operatorPersonId,
                code(),
                "办理人",
                unitId);
        jdbcTemplate.update(
                "insert into sys.iam_user (id, username, person_id, user_type, status, password_hash, password_changed_at, must_change_password, failed_count) values (?, ?, ?, 'INTERNAL', 'ACTIVE', ?, current_timestamp, false, 0)",
                operatorUserId,
                operatorUsername,
                operatorPersonId,
                passwordEncoder.encode(operatorPassword));
        jdbcTemplate.update(
                "insert into sys.auth_role (id, code, name, builtin, enabled) values (?, ?, ?, false, true)",
                roleId,
                code(),
                "人员维护测试角色");
        jdbcTemplate.update(
                "insert into sys.org_post (id, code, name, org_unit_id, sort, enabled) values (?, ?, ?, ?, 0, true)",
                postId,
                code(),
                "人员维护测试岗位",
                unitId);
        jdbcTemplate.update(
                "insert into sys.org_person_post (person_id, post_id, primary_post, start_date) values (?, ?, true, ?)",
                operatorPersonId,
                postId,
                today.minusDays(1));
        jdbcTemplate.update(
                "insert into sys.auth_post_role (post_id, role_id) values (?, ?)", postId, roleId);
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, 'sys:person:edit')",
                roleId);
        jdbcTemplate.update(
                "insert into sys.auth_scope_rule (id, role_id, access, doc_types, org_scope, specialty_scope, domain_scope) values (?, ?, 'WRITE', ARRAY['ORG_PERSON']::varchar(40)[], 'SELF_ORG', 'ALL', 'ALL')",
                UUID.randomUUID(),
                roleId);
        jdbcTemplate.update(
                "insert into sys.org_qualification_type (code, name, category, scope_kind) values (?, ?, 'ROLE', 'NONE')",
                qualificationTypeCode,
                qualificationTypeCode);
        jdbcTemplate.update(
                "insert into sys.org_person_qualification (id, person_id, qual_type_code, valid_from) values (?, ?, ?, ?)",
                qualificationId,
                personId,
                qualificationTypeCode,
                today.minusDays(1));
        jdbcTemplate.update(
                "insert into sys.spring_session (primary_id, session_id, creation_time, last_access_time, max_inactive_interval, expiry_time, principal_name) values (?, ?, 1, 1, 3600, 9999999999999, ?)",
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                username);

        MockHttpSession operatorSession = login(operatorUsername, operatorPassword);
        mockMvc.perform(
                        post("/api/v1/org/persons/{id}/actions/leave", personId)
                                .session(operatorSession)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"version":0,"leftDate":"%s","reason":"scenario"}
                                        """
                                                .formatted(today)))
                .andExpect(status().isNoContent());

        assertEquals(
                "LEFT",
                jdbcTemplate.queryForObject(
                        "select status from sys.org_person where id = ?", String.class, personId));
        assertEquals(
                "DISABLED",
                jdbcTemplate.queryForObject(
                        "select status from sys.iam_user where id = ?", String.class, userId));
        assertEquals(
                "REVOKED",
                jdbcTemplate.queryForObject(
                        "select status from sys.org_person_qualification where id = ?",
                        String.class,
                        qualificationId));
        assertEquals(
                0,
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.spring_session where principal_name = ?",
                        Integer.class,
                        username));
    }

    private UUID createUnit(String typeCode) {
        UUID unitId = UUID.randomUUID();
        String code = code();
        jdbcTemplate.update(
                "insert into sys.org_unit (id, path, depth, code, name, type_code) values (?, ?, 1, ?, ?, ?)",
                unitId,
                "/" + unitId + "/",
                code,
                "单位-" + code,
                typeCode);
        return unitId;
    }

    private MockHttpSession login(String username, String password) throws Exception {
        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/iam/auth/login")
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        java.util.Map.of(
                                                                "username", username,
                                                                "password", password))))
                        .andExpect(status().is2xxSuccessful())
                        .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }
}
