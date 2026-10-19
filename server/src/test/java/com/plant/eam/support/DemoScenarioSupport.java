package com.plant.eam.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

public abstract class DemoScenarioSupport extends PostgresTestSupport {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] PASSWORD_CHARS =
            "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%^&*".toCharArray();

    @Autowired protected MockMvc mockMvc;
    @Autowired protected JdbcTemplate jdbcTemplate;
    @Autowired protected PasswordEncoder passwordEncoder;
    @Autowired protected tools.jackson.databind.ObjectMapper objectMapper;
    @Autowired protected java.time.Clock clock;

    protected DemoUsers createDemoUsers() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UUID authorPerson = UUID.randomUUID();
        UUID approverPerson = UUID.randomUUID();
        UUID authorUser = UUID.randomUUID();
        UUID approverUser = UUID.randomUUID();
        UUID authorRole = UUID.randomUUID();
        UUID approverRole = UUID.randomUUID();
        UUID authorPost = UUID.randomUUID();
        UUID approverPost = UUID.randomUUID();
        String typeCode = "DT_" + suffix;
        String authorRoleCode = "ROLE_A_" + suffix;
        String approverRoleCode = "ROLE_B_" + suffix;
        String authorUsername = "demo-author-" + suffix;
        String approverUsername = "demo-approver-" + suffix;
        String authorPassword = randomPassword();
        String approverPassword = randomPassword();
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));

        jdbcTemplate.update(
                "insert into sys.org_type (code, name, sort, enabled) values (?, ?, 0, true)",
                typeCode,
                typeCode);
        insertOrganization(orgA, "ORG_A_" + suffix, typeCode);
        insertOrganization(orgB, "ORG_B_" + suffix, typeCode);
        insertPerson(authorPerson, "EMP_A_" + suffix, orgA);
        insertPerson(approverPerson, "EMP_B_" + suffix, orgB);
        insertUser(authorUser, authorPerson, authorUsername, authorPassword);
        insertUser(approverUser, approverPerson, approverUsername, approverPassword);
        insertRole(authorRole, authorRoleCode);
        insertRole(approverRole, approverRoleCode);
        insertPost(authorPost, "POST_A_" + suffix, orgA);
        insertPost(approverPost, "POST_B_" + suffix, orgB);
        jdbcTemplate.update(
                "insert into sys.org_person_post (person_id, post_id, primary_post, start_date) values (?, ?, true, ?)",
                authorPerson,
                authorPost,
                today);
        jdbcTemplate.update(
                "insert into sys.org_person_post (person_id, post_id, primary_post, start_date) values (?, ?, true, ?)",
                approverPerson,
                approverPost,
                today);
        jdbcTemplate.update(
                "insert into sys.auth_post_role (post_id, role_id) values (?, ?)",
                authorPost,
                authorRole);
        jdbcTemplate.update(
                "insert into sys.auth_post_role (post_id, role_id) values (?, ?)",
                approverPost,
                approverRole);
        grant(authorRole, "demo:request:create");
        grant(authorRole, "demo:request:view");
        grant(authorRole, "demo:request:submit");
        grant(approverRole, "demo:request:view");
        grant(approverRole, "demo:request:approve");
        jdbcTemplate.update(
                "insert into sys.auth_scope_rule (id, role_id, access, doc_types, org_scope, specialty_scope, domain_scope, created_at, updated_at, version) "
                        + "values (?, ?, 'WRITE', ARRAY['DEMO_REQ']::varchar(40)[], 'SELF_ORG', 'ALL', 'ALL', current_timestamp, current_timestamp, 0)",
                UUID.randomUUID(),
                authorRole);

        return new DemoUsers(
                orgA,
                orgB,
                authorUser,
                approverUser,
                authorUsername,
                approverUsername,
                authorPassword,
                approverPassword);
    }

    private void insertOrganization(UUID id, String code, String typeCode) {
        jdbcTemplate.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, sort, status, created_at, updated_at, version) "
                        + "values (?, null, ?, 1, ?, ?, ?, 0, 'ACTIVE', current_timestamp, current_timestamp, 0)",
                id,
                "/" + id + "/",
                code,
                code,
                typeCode);
    }

    private void insertPerson(UUID id, String employeeNo, UUID orgId) {
        jdbcTemplate.update(
                "insert into sys.org_person (id, emp_no, name, person_type, org_unit_id, status, created_at, updated_at, version) "
                        + "values (?, ?, ?, 'EMPLOYEE', ?, 'ACTIVE', current_timestamp, current_timestamp, 0)",
                id,
                employeeNo,
                employeeNo,
                orgId);
    }

    private void insertUser(UUID id, UUID personId, String username, String password) {
        jdbcTemplate.update(
                "insert into sys.iam_user (id, username, person_id, user_type, status, password_hash, password_changed_at, must_change_password, failed_count, created_at, updated_at, version) "
                        + "values (?, ?, ?, 'INTERNAL', 'ACTIVE', ?, current_timestamp, false, 0, current_timestamp, current_timestamp, 0)",
                id,
                username,
                personId,
                passwordEncoder.encode(password));
    }

    private void insertRole(UUID id, String code) {
        jdbcTemplate.update(
                "insert into sys.auth_role (id, code, name, builtin, enabled, created_at, updated_at, version) "
                        + "values (?, ?, ?, false, true, current_timestamp, current_timestamp, 0)",
                id,
                code,
                code);
    }

    private void insertPost(UUID id, String code, UUID orgId) {
        jdbcTemplate.update(
                "insert into sys.org_post (id, code, name, org_unit_id, sort, enabled, created_at, updated_at, version) "
                        + "values (?, ?, ?, ?, 0, true, current_timestamp, current_timestamp, 0)",
                id,
                code,
                code,
                orgId);
    }

    private void grant(UUID roleId, String permissionCode) {
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) values (?, ?)",
                roleId,
                permissionCode);
    }

    private static String randomPassword() {
        char[] value = new char[32];
        for (int index = 0; index < value.length; index++) {
            value[index] = PASSWORD_CHARS[RANDOM.nextInt(PASSWORD_CHARS.length)];
        }
        return new String(value);
    }

    protected MockHttpSession login(String username, String password) throws Exception {
        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/iam/auth/login")
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        java.util.Map.of(
                                                                "username", username,
                                                                "password", password))))
                        .andExpect(status().is2xxSuccessful())
                        .andReturn();
        assertThat(result.getRequest().getSession(false)).isNotNull();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    protected UUID createRequest(DemoUsers users, MockHttpSession authorSession) throws Exception {
        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/demo/requests")
                                        .session(authorSession)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        java.util.Map.of(
                                                                "title",
                                                                "DEMO_REQ_" + UUID.randomUUID(),
                                                                "description",
                                                                "阶段骨架验收",
                                                                "approverUserId",
                                                                users.approverUserId))))
                        .andExpect(status().is2xxSuccessful())
                        .andReturn();
        return UUID.fromString(
                objectMapper
                        .readTree(result.getResponse().getContentAsString())
                        .get("id")
                        .asString());
    }

    protected UUID uploadAndAttachPhoto(DemoUsers users, MockHttpSession session, UUID docId)
            throws Exception {
        byte[] image = sampleJpeg();
        MockMultipartFile upload = new MockMultipartFile("file", "demo.jpg", "image/jpeg", image);
        MvcResult uploadResult =
                mockMvc.perform(
                                multipart("/api/v1/file/files")
                                        .file(upload)
                                        .param("category", "PHOTO")
                                        .session(session)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf()))
                        .andExpect(status().is2xxSuccessful())
                        .andReturn();
        UUID fileId =
                UUID.fromString(
                        objectMapper
                                .readTree(uploadResult.getResponse().getContentAsString())
                                .get("id")
                                .asString());
        mockMvc.perform(
                        post("/api/v1/demo/requests/{id}/actions/attachments", docId)
                                .session(session)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                java.util.Map.of(
                                                        "fileId", fileId, "category", "PHOTO"))))
                .andExpect(status().is2xxSuccessful());
        return fileId;
    }

    protected void submit(MockHttpSession session, UUID docId) throws Exception {
        long version =
                jdbcTemplate.queryForObject(
                        "select version from demo.demo_request where id = ?", Long.class, docId);
        mockMvc.perform(
                        post("/api/v1/demo/requests/{id}/actions/submit", docId)
                                .session(session)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                java.util.Map.of(
                                                        "version",
                                                        version,
                                                        "params",
                                                        java.util.Map.of()))))
                .andExpect(status().is2xxSuccessful());
    }

    protected UUID pendingTaskId(UUID assigneeUserId) {
        return jdbcTemplate.queryForObject(
                "select id from wf.apv_task where assignee_user_id = ? and status = 'PENDING' order by created_at desc limit 1",
                UUID.class,
                assigneeUserId);
    }

    protected long approvalTaskVersion(UUID taskId) {
        return jdbcTemplate.queryForObject(
                "select version from wf.apv_task where id = ?", Long.class, taskId);
    }

    protected void grantUserPermission(UUID userId, String permissionCode) {
        jdbcTemplate.update(
                "insert into sys.auth_role_permission (role_id, permission_code) select distinct r.role_id, ? from sys.iam_user u join sys.org_person_post pp on pp.person_id = u.person_id join sys.auth_post_role r on r.post_id = pp.post_id where u.id = ? and not exists (select 1 from sys.auth_role_permission existing where existing.role_id = r.role_id and existing.permission_code = ?)",
                permissionCode,
                userId,
                permissionCode);
    }

    protected TestUser createAdditionalApprover() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        UUID orgId = UUID.randomUUID();
        UUID personId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        String username = "demo-approver-extra-" + suffix;
        String password = randomPassword();
        String orgType = "DT_C_" + suffix;
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        jdbcTemplate.update(
                "insert into sys.org_type (code, name, sort, enabled) values (?, ?, 0, true)",
                orgType,
                orgType);
        insertOrganization(orgId, "ORG_C_" + suffix, orgType);
        insertPerson(personId, "EMP_C_" + suffix, orgId);
        insertUser(userId, personId, username, password);
        insertRole(roleId, "ROLE_C_" + suffix);
        insertPost(postId, "POST_C_" + suffix, orgId);
        jdbcTemplate.update(
                "insert into sys.org_person_post (person_id, post_id, primary_post, start_date) values (?, ?, true, ?)",
                personId,
                postId,
                today);
        jdbcTemplate.update(
                "insert into sys.auth_post_role (post_id, role_id) values (?, ?)", postId, roleId);
        grant(roleId, "demo:request:view");
        grant(roleId, "demo:request:approve");
        return new TestUser(userId, username, password);
    }

    protected ObjectNode flowDefinition(MockHttpSession session, String flowCode) throws Exception {
        MvcResult result =
                mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .get("/api/v1/approval/flows/{flowCode}", flowCode)
                                        .session(session))
                        .andExpect(
                                responseResult ->
                                        assertThat(responseResult.getResponse().getStatus())
                                                .withFailMessage(
                                                        responseResult
                                                                .getResponse()
                                                                .getContentAsString())
                                                .isEqualTo(200))
                        .andReturn();
        return (ObjectNode)
                objectMapper.readTree(result.getResponse().getContentAsString()).get("definition");
    }

    protected JsonNode publishFlow(MockHttpSession session, ObjectNode definition)
            throws Exception {
        MvcResult draftResult =
                mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .put(
                                                "/api/v1/approval/flows/{flowCode}",
                                                definition.path("flowCode").asString())
                                        .session(session)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        java.util.Map.of(
                                                                "definition",
                                                                definition,
                                                                "expectedVersion",
                                                                -1))))
                        .andExpect(
                                result ->
                                        assertThat(result.getResponse().getStatus())
                                                .withFailMessage(
                                                        result.getResponse().getContentAsString())
                                                .isEqualTo(200))
                        .andReturn();
        JsonNode draft = objectMapper.readTree(draftResult.getResponse().getContentAsString());
        MvcResult publishResult =
                mockMvc.perform(
                                post(
                                                "/api/v1/approval/flows/{flowCode}/actions/publish",
                                                definition.path("flowCode").asString())
                                        .session(session)
                                        .with(
                                                org.springframework.security.test.web.servlet
                                                        .request
                                                        .SecurityMockMvcRequestPostProcessors
                                                        .csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        java.util.Map.of(
                                                                "versionId",
                                                                draft.get("versionId").asString(),
                                                                "version",
                                                                draft.get("version").asLong(),
                                                                "changeNote",
                                                                "自动化验收场景流程定义"))))
                        .andExpect(
                                result ->
                                        assertThat(result.getResponse().getStatus())
                                                .withFailMessage(
                                                        result.getResponse().getContentAsString())
                                                .isEqualTo(200))
                        .andReturn();
        return objectMapper.readTree(publishResult.getResponse().getContentAsString());
    }

    protected void approve(MockHttpSession session, UUID taskId) throws Exception {
        mockMvc.perform(
                        post("/api/v1/approval/tasks/{id}/actions/approve", taskId)
                                .session(session)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                java.util.Map.of(
                                                        "version",
                                                        approvalTaskVersion(taskId),
                                                        "opinion",
                                                        "同意"))))
                .andExpect(status().is2xxSuccessful());
    }

    protected static byte[] sampleJpeg() throws Exception {
        BufferedImage image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        graphics.setColor(Color.BLACK);
        graphics.drawRect(20, 20, 600, 440);
        graphics.dispose();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", output);
        return output.toByteArray();
    }

    public static final class DemoUsers {
        final UUID authorOrgId;
        final UUID approverOrgId;
        final UUID authorUserId;
        final UUID approverUserId;
        final String authorUsername;
        final String approverUsername;
        final String authorPassword;
        final String approverPassword;

        DemoUsers(
                UUID authorOrgId,
                UUID approverOrgId,
                UUID authorUserId,
                UUID approverUserId,
                String authorUsername,
                String approverUsername,
                String authorPassword,
                String approverPassword) {
            this.authorOrgId = authorOrgId;
            this.approverOrgId = approverOrgId;
            this.authorUserId = authorUserId;
            this.approverUserId = approverUserId;
            this.authorUsername = authorUsername;
            this.approverUsername = approverUsername;
            this.authorPassword = authorPassword;
            this.approverPassword = approverPassword;
        }

        public UUID authorUserId() {
            return authorUserId;
        }

        public UUID authorOrgId() {
            return authorOrgId;
        }

        public UUID approverUserId() {
            return approverUserId;
        }

        public String authorUsername() {
            return authorUsername;
        }

        public String approverUsername() {
            return approverUsername;
        }

        public String authorPassword() {
            return authorPassword;
        }

        public String approverPassword() {
            return approverPassword;
        }
    }

    public record TestUser(UUID userId, String username, String password) {}
}
