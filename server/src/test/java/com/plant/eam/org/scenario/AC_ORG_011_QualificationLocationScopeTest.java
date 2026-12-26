package com.plant.eam.org.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.org.api.QualificationApi;
import com.plant.eam.org.app.OrgQualificationService;
import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.io.*;
import java.time.*;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-ORG-011 T03 和直接维护均需核对全部关联位置（Q-668）")
class AC_ORG_011_QualificationLocationScopeTest extends OrgApiScenarioSupport {
    @Autowired QualificationApi qualifications;
    @Autowired OrgQualificationService service;
    @Autowired PlatformTransactionManager transactions;
    private static final String BASE = "/api/v1/org/qualifications";
    OrgOperator op;
    MockHttpSession session;
    String type, emp;
    LocalDate date;

    record Loc(UUID id, String code) {}

    @BeforeEach
    void fixture() throws Exception {
        op = createOrgOperator();

        jdbcTemplate.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'READ',ARRAY['ASSET_LOCATION']::varchar(40)[],'SELF_ORG','ALL','ALL',0)",
                UUID.randomUUID(),
                op.roleId());
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        session = op.session();
        type = code();
        date = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        emp = employee(op.userId());
        send(
                        "/api/v1/org/qualification-types",
                        Map.of(
                                "code",
                                type,
                                "name",
                                "虚构资格",
                                "category",
                                "CERT",
                                "scopeKind",
                                "LOCATION",
                                "defaultValidMonths",
                                12,
                                "remindDays",
                                30,
                                "requiresAttachment",
                                false,
                                "enabled",
                                true))
                .andExpect(status().isCreated());
    }

    Loc location(UUID org, String status) {
        var id = UUID.randomUUID();
        var code = code().substring(0, 18);
        jdbcTemplate.update(
                "insert into asset.location(id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id,status) values(?,?,1,'AREA',?,'虚构位置',?,?,?)",
                id,
                "/" + id + "/",
                code,
                org,
                org,
                status);
        return new Loc(id, code);
    }

    String employee(UUID user) {
        return jdbcTemplate.queryForObject(
                "select p.emp_no from sys.org_person p join sys.iam_user u on p.id=u.person_id where u.id=?",
                String.class,
                user);
    }

    ResultActions send(String path, Object body) throws Exception {
        return mockMvc.perform(
                post(path)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(body)));
    }

    JsonNode body(ResultActions r) throws Exception {
        return objectMapper.readTree(r.andReturn().getResponse().getContentAsByteArray());
    }

    JsonNode preview(String... codes) throws Exception {
        byte[] template =
                mockMvc.perform(get("/api/v1/imports/defs/T03_QUAL/template").session(session))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray();
        var stream = new ByteArrayOutputStream();
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(template))) {
            for (int i = 0; i < codes.length; i++) {
                var row = book.getSheet("data").createRow(2 + i);
                row.createCell(0).setCellValue(emp);
                row.createCell(1).setCellValue(type);
                row.createCell(2).setCellValue(codes[i]);
                row.createCell(4).setCellValue(date.plusDays(i).toString());
            }
            book.write(stream);
        }
        var file =
                new MockMultipartFile(
                        "file",
                        "qualification.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        stream.toByteArray());
        var uploaded =
                body(
                        mockMvc.perform(
                                        multipart("/api/v1/file/files")
                                                .file(file)
                                                .param("category", "IMPORT")
                                                .session(session)
                                                .with(csrf()))
                                .andExpect(status().is2xxSuccessful()));
        return body(
                send(
                                "/api/v1/imports/jobs",
                                Map.of(
                                        "defCode",
                                        "T03_QUAL",
                                        "params",
                                        Map.of(),
                                        "attachments",
                                        List.of(),
                                        "sourceFileId",
                                        uploaded.get("id").asText()))
                        .andExpect(status().isCreated()));
    }

    ResultActions confirm(JsonNode job) throws Exception {
        return send(
                "/api/v1/imports/jobs/" + job.get("id").asText() + "/actions/confirm",
                Map.of("version", job.get("version").asInt()));
    }

    int count() {
        return jdbcTemplate.queryForObject(
                "select count(*) from sys.org_person_qualification where qual_type_code=?",
                Integer.class,
                type);
    }

    int audits() {
        return jdbcTemplate.queryForObject(
                "select count(*) from sys.aud_log where action in ('org.qualification.grant','org.qualification.update','org.qualification.revoke') and operator_id=?",
                Integer.class,
                op.userId());
    }

    String list() throws Exception {
        return mockMvc.perform(get(BASE).session(session).param("typeCode", type))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    void allowLocationRead() throws Exception {
        grantUserPermission(op.userId(), "asset:location:view");
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        session = login(op.users().authorUsername(), op.users().authorPassword());
    }

    void transfer(Loc loc) {
        assertThat(
                        jdbcTemplate.update(
                                "update asset.location set owner_org_id=?,effective_owner_org_id=?,version=version+1 where id=?",
                                op.otherOrgUnitId(),
                                op.otherOrgUnitId(),
                                loc.id))
                .isOne();
    }

    Map<String, Object> command(UUID... ids) {
        return Map.of(
                "personId",
                op.personId(),
                "typeCode",
                type,
                "validFrom",
                date.toString(),
                "locationIds",
                List.of(ids));
    }

    ResultActions update(JsonNode grant, UUID... ids) throws Exception {
        var data = new HashMap<>(command(ids));
        data.put("version", grant.get("version").asInt());
        return mockMvc.perform(
                put(BASE + "/{id}", grant.get("id").asString())
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(data)));
    }

    ResultActions revoke(JsonNode grant) throws Exception {
        return send(
                BASE + "/" + grant.get("id").asString() + "/actions/revoke",
                Map.of("version", grant.get("version").asInt()));
    }

    @Test
    @DisplayName("AC-ORG-011/006 混合范围、越界与未知位置拒绝，预览、直授均不泄露标识或产生授权")
    void mixedAndUnknown() throws Exception {
        allowLocationRead();
        var own = location(op.orgUnitId(), "ACTIVE");
        var other = location(op.otherOrgUnitId(), "ACTIVE");
        var bad = preview(own.code, own.code + ";" + other.code);
        var missing = preview(own.code, own.code + ";UNKNOWN");
        assertThat(bad.get("errorRows").asInt()).isOne();
        assertThat(bad.get("rowIssues")).isEqualTo(missing.get("rowIssues"));
        assertThat(bad.get("rowIssues").toString())
                .contains("locationCodes")
                .doesNotContain(other.code);
        assertThat(bad.toString()).doesNotContain(other.id.toString());
        assertThat(body(confirm(bad).andExpect(status().isConflict())).toString())
                .doesNotContain(other.id.toString());
        var denied = body(send(BASE, command(own.id, other.id)).andExpect(status().isNotFound()));
        var unknown =
                body(
                        send(BASE, command(own.id, UUID.randomUUID()))
                                .andExpect(status().isNotFound()));
        assertThat(denied.get("code")).isEqualTo(unknown.get("code"));
        assertThat(denied.toString()).doesNotContain(other.id.toString(), other.code);
        assertThat(count()).isZero();
        assertThat(audits()).isZero();
        assertThat(list()).isEqualTo("[]");
        assertThat(qualifications.isValid(op.personId(), type, date, other.id)).isFalse();
    }

    @Test
    @DisplayName("AC-ORG-011/006 有位置读范围但无查看权，或有人员读权但无资格写范围，均不得授权")
    void permissionAndPersonScope() throws Exception {
        var own = location(op.orgUnitId(), "ACTIVE");
        assertThat(preview(own.code).get("errorRows").asInt()).isOne();
        send(BASE, command(own.id)).andExpect(status().isNotFound());
        allowLocationRead();
        assertThat(
                        jdbcTemplate.update(
                                "update sys.auth_scope_rule set access='READ' where role_id=? and 'ORG_PERSON_QUAL'=any(doc_types) and access='WRITE'",
                                op.roleId()))
                .isOne();
        jdbcTemplate.update("update sys.auth_version set version=version+1 where id=1");
        var denied = preview(own.code);
        assertThat(denied.get("errorRows").asInt()).isOne();
        confirm(denied).andExpect(status().isConflict());
        send(BASE, command(own.id)).andExpect(status().isNotFound());
        assertThat(count()).isZero();
        assertThat(audits()).isZero();
    }

    @Test
    @DisplayName("AC-ORG-011 第 501 行位置预览后转出，确认不提交前一批资格或授权审计")
    void lostBeforeConfirmation() throws Exception {
        allowLocationRead();
        var own = location(op.orgUnitId(), "ACTIVE");
        var moved = location(op.orgUnitId(), "ACTIVE");
        String[] codes = new String[501];
        Arrays.fill(codes, own.code);
        codes[500] = moved.code;
        var job = preview(codes);
        assertThat(job.get("totalRows").asInt()).isEqualTo(codes.length);
        assertThat(job.get("errorRows").asInt()).isZero();
        transfer(moved);
        var result = body(confirm(job).andExpect(status().isOk()));
        assertThat(result.get("status").asString()).isEqualTo("FAILED");
        assertThat(result.get("createdRows").asInt()).isZero();
        assertThat(result.get("updatedRows").asInt()).isZero();
        assertThat(result.toString()).doesNotContain(moved.id.toString());
        assertThat(count()).isZero();
        assertThat(audits()).isZero();
    }

    @Test
    @DisplayName("AC-ORG-006 直授审计后另一个事务收回位置读范围，提交时整笔回滚")
    void lostAtCommit() throws Exception {
        allowLocationRead();
        var own = location(op.orgUnitId(), "ACTIVE");
        var otherTx = new TransactionTemplate(transactions);
        otherTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        authenticateAs(op);
        try {
            assertThatThrownBy(
                            () ->
                                    new TransactionTemplate(transactions)
                                            .executeWithoutResult(
                                                    tx -> {
                                                        service.grant(
                                                                new OrgQualificationService
                                                                        .QualificationCommand(
                                                                        op.personId(),
                                                                        type,
                                                                        List.of(own.id),
                                                                        List.of(),
                                                                        null,
                                                                        null,
                                                                        date,
                                                                        null,
                                                                        List.of()),
                                                                null);
                                                        assertThat(count()).isOne();
                                                        assertThat(audits()).isOne();
                                                        otherTx.executeWithoutResult(
                                                                other -> {
                                                                    assertThat(
                                                                                    jdbcTemplate
                                                                                            .update(
                                                                                                    "update sys.auth_scope_rule set enabled=false where role_id=? and 'ASSET_LOCATION'=any(doc_types)",
                                                                                                    op
                                                                                                            .roleId()))
                                                                            .isOne();
                                                                    jdbcTemplate.update(
                                                                            "update sys.auth_version set version=version+1 where id=1");
                                                                });
                                                    }))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            ex -> assertThat(ex.code()).isEqualTo("COMMON-404"));
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select enabled from sys.auth_scope_rule where role_id=? and 'ASSET_LOCATION'=any(doc_types)",
                                Boolean.class,
                                op.roleId()))
                .isFalse();
        assertThat(count()).isZero();
        assertThat(audits()).isZero();
    }

    @Test
    @DisplayName("AC-ORG-011/006/003 部分失权隐藏整条授权，不能覆盖或撤销，不改变内部事实或其他可见授权")
    void existingGrant() throws Exception {
        allowLocationRead();
        var own = location(op.orgUnitId(), "ACTIVE");
        var moved = location(op.orgUnitId(), "ACTIVE");
        var first = body(send(BASE, command(own.id)).andExpect(status().isCreated()));
        var both = body(update(first, own.id, moved.id).andExpect(status().isOk()));
        assertThat(both.get("locationIds").size()).isEqualTo(2);
        var next = new HashMap<>(command(own.id));
        next.put("validFrom", date.plusDays(1).toString());
        var visible = body(send(BASE, next).andExpect(status().isCreated()));
        assertThat(list()).contains(moved.id.toString(), own.id.toString());
        var pending = preview(own.code);
        assertThat(pending.get("errorRows").asInt()).isZero();
        transfer(moved);
        var after = objectMapper.readTree(list());
        assertThat(after.size()).isOne();
        assertThat(after.get(0).get("id")).isEqualTo(visible.get("id"));
        assertThat(after.toString()).doesNotContain(moved.id.toString(), both.get("id").asString());
        assertThat(preview(own.code).get("errorRows").asInt()).isOne();
        confirm(pending).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        update(both, own.id).andExpect(status().isNotFound());
        update(visible, moved.id).andExpect(status().isNotFound());
        revoke(both).andExpect(status().isNotFound());
        assertThat(qualifications.isValid(op.personId(), type, date, moved.id)).isTrue();
        assertThat(qualifications.isValid(op.personId(), type, date.plusYears(2), moved.id))
                .isFalse();
        assertThat(count()).isEqualTo(2);
        assertThat(audits()).isEqualTo(3);
        assertThat(
                        jdbcTemplate.update(
                                "update asset.location set status='DISABLED' where id=?", own.id))
                .isOne();
        assertThat(list())
                .contains(visible.get("id").asString(), own.id.toString())
                .doesNotContain(moved.id.toString());
        assertThat(qualifications.isValid(op.personId(), type, date.plusDays(1), own.id)).isFalse();
        revoke(visible).andExpect(status().isNoContent());
        assertThat(audits()).isEqualTo(4);
    }
}
