package com.plant.eam.contractor.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.contractor.api.ContractorQualificationApi;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_CTR_001_AdmissionTest extends AuthzScenarioSupport {
    @Autowired SensitiveFieldApi cipher;
    @Autowired ContractorQualificationApi eligibility;
    private UUID company, person, actor;
    private MockHttpSession session;

    @BeforeEach
    void create() throws Exception {
        var users = createDemoUsers();
        actor = users.authorUserId();
        for (String code : List.of("company:view", "person:view", "blacklist:edit", "exam:view"))
            grantUserPermission(actor, "contractor:" + code);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(role_id,access,doc_types,org_scope) values(?,'WRITE',ARRAY['CONTRACTOR_COMPANY']::varchar(40)[],'ALL')",
                authorRoleId(users));
        session = login(users.authorUsername(), users.authorPassword());
        company = UUID.randomUUID();
        person = UUID.randomUUID();
        authzJdbc.update(
                """
            insert into contractor.company(id,name,owner_org_id,specialty_code,valid_from,enabled,created_at,updated_at,created_by,updated_by,admitted_until)
            values(?,'虚构检修组',?,'S-A','2023-01-01',true,current_timestamp,current_timestamp,?,?,'2099-01-01')
            """,
                company,
                users.authorOrgId(),
                actor,
                actor);
        var value = cipher.protect("虚构证件" + person);
        authzJdbc.update(
                "insert into contractor.ext_person(id,company_id,name,identity_hash,identity_cipher,identity_mask,created_by) values(?,?,'虚构人员',?,?,?,?)",
                person,
                company,
                value.hash(),
                value.encrypted(),
                value.masked(),
                actor);
    }

    @Test
    @DisplayName("AC-CTR-001 档案不泄露密文、摘要和原号码，无权显号拒绝")
    void masked() throws Exception {
        var response =
                mockMvc.perform(get("/api/v1/contractor/companies/" + company).session(session))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(response.getResponse().getContentAsString())
                .contains(person.toString())
                .doesNotContain("identity_hash", "identityCipher", "虚构证件" + person);
        mockMvc.perform(
                        post("/api/v1/contractor/persons/" + person + "/actions/reveal")
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("AC-CTR-002 黑名单单位即时阻断资格，跨公司对象不可替换")
    void blocked() throws Exception {
        var url = "/api/v1/contractor/companies/" + company + "/blacklist";
        mockMvc.perform(
                        post(url)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "reason",
                                                        "虚构限制",
                                                        "personId",
                                                        UUID.randomUUID()))))
                .andExpect(status().isNotFound());
        assertThat(eligibility.check(company, person).blocked()).isFalse();
        mockMvc.perform(
                        post(url)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"reason\":\"虚构限制\"}"))
                .andExpect(status().isOk());
        assertThat(eligibility.check(company, person).blocked()).isTrue();
    }

    @Test
    @DisplayName("AC-CTR-006 AC-CTR-012 同一违章重复到达只触发一轮重训，原卷不复用")
    void violation() {
        UUID source = UUID.randomUUID();
        for (int i = 0; i < 2; i++) eligibility.violation(company, person, source, 1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select generation from contractor.ext_person where id=?",
                                Integer.class,
                                person))
                .isOne();
        assertThat(eligibility.check(company, person).passedLevels()).isEmpty();
    }

    @Test
    @DisplayName("AC-CTR-012 人员和单位在同一笔违章达到各自阈值，限制不能串用")
    void twoTargets() {
        eligibility.violation(company, person, UUID.randomUUID(), 24);
        assertThat(
                        authzJdbc.queryForObject(
                                "select suspended from contractor.company where id=?",
                                Boolean.class,
                                company))
                .isTrue();
        assertThat(
                        authzJdbc.queryForObject(
                                """
            select count(*) from contractor.blacklist where company_id=? and person_id=? and lifted_at is null
            """,
                                Integer.class,
                                company,
                                person))
                .isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                """
            select count(*) from contractor.blacklist where company_id=? and person_id is null
            """,
                                Integer.class,
                                company))
                .isZero();
        assertThat(eligibility.check(company, person).admitted()).isFalse();
    }

    @Test
    @DisplayName("AC-CTR-014 没有清退依据不允许按建档时间删除人脸")
    void retention() {
        var now = LocalDate.of(2026, 12, 20);
        assertThat(ContractorQualificationApi.purgeDue(null, null, now, 12)).isFalse();
        assertThat(
                        ContractorQualificationApi.purgeDue(
                                now.minusMonths(13), now.minusDays(1), now, 12))
                .isFalse();
        assertThat(ContractorQualificationApi.purgeDue(now.minusMonths(13), null, now, 12))
                .isTrue();
    }
}
