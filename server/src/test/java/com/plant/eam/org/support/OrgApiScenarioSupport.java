package com.plant.eam.org.support;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.List;
import java.util.UUID;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MvcResult;

public abstract class OrgApiScenarioSupport extends DemoScenarioSupport {

    protected String code() {
        return "AC" + UUID.randomUUID().toString().replace("-", "").toUpperCase().substring(0, 30);
    }

    protected OrgOperator createOrgOperator() {
        DemoUsers users = createDemoUsers();
        UUID userId = users.authorUserId();
        UUID personId =
                jdbcTemplate.queryForObject(
                        "select person_id from sys.iam_user where id = ?", UUID.class, userId);
        UUID orgUnitId =
                jdbcTemplate.queryForObject(
                        "select org_unit_id from sys.org_person where id = ?",
                        UUID.class,
                        personId);
        UUID otherOrgUnitId =
                jdbcTemplate.queryForObject(
                        "select org_unit_id from sys.org_person where id = (select person_id from sys.iam_user where id = ?)",
                        UUID.class,
                        users.approverUserId());
        UUID roleId =
                jdbcTemplate.queryForObject(
                        "select apr.role_id from sys.auth_post_role apr join sys.org_person_post assignment on assignment.post_id = apr.post_id where assignment.person_id = ? order by assignment.start_date desc limit 1",
                        UUID.class,
                        personId);
        for (String permission :
                List.of(
                        "sys:person:view",
                        "sys:person:edit",
                        "sys:qual:view",
                        "sys:qual:edit",
                        "sys:org:view",
                        "sys:org:edit")) {
            jdbcTemplate.update(
                    "insert into sys.auth_role_permission (role_id, permission_code) values (?, ?) on conflict do nothing",
                    roleId,
                    permission);
        }
        jdbcTemplate.update(
                "insert into sys.auth_scope_rule (id, role_id, access, doc_types, org_scope, specialty_scope, domain_scope) values (?, ?, 'WRITE', ARRAY['ORG_PERSON','ORG_PERSON_POST','ORG_PERSON_QUAL','ORG_QUAL']::varchar(40)[], 'SELF_ORG', 'ALL', 'ALL')",
                UUID.randomUUID(),
                roleId);
        try {
            return new OrgOperator(
                    users,
                    userId,
                    personId,
                    orgUnitId,
                    otherOrgUnitId,
                    roleId,
                    login(users.authorUsername(), users.authorPassword()));
        } catch (Exception exception) {
            throw new IllegalStateException("创建组织接口验收会话失败", exception);
        }
    }

    protected UUID upload(String category, MockHttpSession session) throws Exception {
        MockMultipartFile file =
                new MockMultipartFile("file", "scenario.jpg", "image/jpeg", sampleJpeg());
        MvcResult result =
                mockMvc.perform(
                                multipart("/api/v1/file/files")
                                        .file(file)
                                        .param("category", category)
                                        .session(session)
                                        .with(csrf()))
                        .andReturn();
        if (!org.springframework.http.HttpStatus.valueOf(result.getResponse().getStatus())
                .is2xxSuccessful()) {
            throw new AssertionError(
                    "文件上传失败：HTTP "
                            + result.getResponse().getStatus()
                            + " "
                            + result.getResponse().getContentAsString());
        }
        return UUID.fromString(
                objectMapper
                        .readTree(result.getResponse().getContentAsString())
                        .get("id")
                        .asString());
    }

    protected void authenticateAs(OrgOperator operator) {
        UserPrincipal principal =
                new UserPrincipal(
                        operator.userId(),
                        operator.personId(),
                        operator.orgUnitId(),
                        operator.users().authorUsername(),
                        false,
                        List.of(
                                "sys:person:view",
                                "sys:person:edit",
                                "sys:qual:view",
                                "sys:qual:edit",
                                "sys:org:view",
                                "sys:org:edit"));
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
    }

    protected record OrgOperator(
            DemoUsers users,
            UUID userId,
            UUID personId,
            UUID orgUnitId,
            UUID otherOrgUnitId,
            UUID roleId,
            MockHttpSession session) {}
}
