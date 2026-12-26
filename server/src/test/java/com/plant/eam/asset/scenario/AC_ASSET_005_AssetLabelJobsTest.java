package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.print.app.PrintService;
import com.plant.eam.print.infra.OfflinePdfRenderer;
import com.plant.eam.support.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.*;
import org.springframework.test.context.bean.override.mockito.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@DemoIntegrationTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("AC-ASSET-005 标签批次与 AC-PRT-001 私有打印任务")
class AC_ASSET_005_AssetLabelJobsTest extends DemoScenarioSupport {
    private static final String LABELS = "/api/v1/asset/labels";
    private static final String PDF = "/api/v1/print/pdf";
    private static final String JOBS = "/api/v1/print/jobs/";
    private static final String EQUIP = "EQUIP_LABEL";
    private static final String LOC = "LOC_LABEL";
    private static final String SMALL = "LABEL_60X40";
    private static final String LARGE = "LABEL_100X70";
    private static final String PRINT = "asset:label:print";
    private static final String VIEW = "asset:equipment:view";
    private static final String LOCATION_VIEW = "asset:location:view";

    @MockitoBean(name = "applicationTaskExecutor")
    AsyncTaskExecutor executor;

    @MockitoSpyBean OfflinePdfRenderer renderer;

    @MockitoSpyBean(name = "auditHashService")
    AuditApi audit;

    @Autowired PrintService print;
    private final Deque<Runnable> queue = new ArrayDeque<>();
    private DemoUsers users;
    private MockHttpSession session;
    private UUID first, second, outside, location, assignment, otherOrg;
    private int sequence;

    @BeforeAll
    void fixtures() throws Exception {
        template(EQUIP, "EQUIPMENT", SMALL);
        template(LOC, "ASSET_LOCATION", LARGE);
        template("OTHER_LABEL", "EQUIPMENT", SMALL);
    }

    private void template(String code, String type, String paper) throws Exception {
        var template =
                jdbcTemplate.queryForObject(
                        "insert into sys.prt_template(code,name,doc_type,paper) values(?,'虚构标签',?,?) returning id",
                        UUID.class,
                        code,
                        type,
                        paper);
        String name = code.equals(LOC) ? LOC : EQUIP;
        String html = resource(name + "/template.hbs").replace("设备本体", "虚构设备");
        var version =
                jdbcTemplate.queryForObject(
                        "insert into sys.prt_template_version(template_id,version_no,status,published_at,html,css) values(?,7,'PUBLISHED',current_timestamp,?,?) returning id",
                        UUID.class,
                        template,
                        html,
                        resource("label.css"));
        jdbcTemplate.update(
                "update sys.prt_template set current_version_id=? where id=?", version, template);
    }

    private String resource(String file) throws Exception {
        return new ClassPathResource("print-templates/" + file)
                .getContentAsString(StandardCharsets.UTF_8);
    }

    @BeforeEach
    void prepare() {
        users = createDemoUsers();
        sequence++;
        var type =
                jdbcTemplate.queryForObject(
                        "insert into asset.equip_class(path,level,code,name,domain_code,specialty_code) values('/C/',1,?,'泵','D-A','S-A') returning id",
                        UUID.class,
                        "LABEL" + sequence);
        first = equipment(type, 1, users.authorOrgId());
        second = equipment(type, 2, users.authorOrgId());
        otherOrg =
                jdbcTemplate.queryForObject(
                        "select p.org_unit_id from sys.iam_user u join sys.org_person p on p.id=u.person_id where u.id=?",
                        UUID.class,
                        users.approverUserId());
        outside = equipment(type, 3, otherOrg);
        location =
                jdbcTemplate.queryForObject(
                        "insert into asset.location(path,depth,node_type,code,tag_no,name,effective_owner_org_id) values('/L/',1,'TAG',?,?,'虚构位置',?) returning id",
                        UUID.class,
                        "LOC_" + sequence,
                        "P-26" + sequence,
                        users.authorOrgId());
        jdbcTemplate.update(
                """
                insert into sys.auth_scope_rule (id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope)
                select uuidv7(),pr.role_id,'READ',ARRAY['EQUIPMENT','ASSET_LOCATION'],'SELF_ORG','ALL','ALL'
                from sys.auth_post_role pr join sys.org_person_post pp on pp.post_id=pr.post_id
                join sys.iam_user u on u.person_id=pp.person_id where u.id=?
                """,
                users.authorUserId());
        queue.clear();
        doAnswer(
                        call -> {
                            queue.add(call.getArgument(0));
                            return null;
                        })
                .when(executor)
                .execute(any(Runnable.class));
    }

    private String code(int n) {
        return "EQ" + (2600000 + sequence * 10 + n);
    }

    private UUID equipment(UUID type, int n, UUID owner) {
        return jdbcTemplate.queryForObject(
                "insert into asset.equipment(equip_code,name,class_id,specialty_code,domain_code,owner_org_id,use_status,remark) values(?,'虚构泵',?,'S-A','D-A',?,'STANDBY','PRIVATE-LABEL') returning id",
                UUID.class,
                code(n),
                type,
                owner);
    }

    private void signIn(boolean printable, String... views) throws Exception {
        for (String permission : views) grantUserPermission(users.authorUserId(), permission);
        if (printable) {
            // 仅临时库内的虚构时效授权，便于在原登录上下文中撤销或使其过期。
            var role =
                    jdbcTemplate.queryForObject(
                            "insert into sys.auth_role(code,name,builtin,enabled) values(?,'虚构临时权限',false,true) returning id",
                            UUID.class,
                            "TEMP_LABEL_" + sequence);
            jdbcTemplate.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    PRINT);
            assignment =
                    jdbcTemplate.queryForObject(
                            "insert into sys.auth_user_role(user_id,role_id,valid_from,reason) values(?,?,current_date-10,'虚构') returning id",
                            UUID.class,
                            users.authorUserId(),
                            role);
        }
        session = login(users.authorUsername(), users.authorPassword());
    }

    @Test
    @DisplayName("AC-ASSET-005 四项权限只登记，无默认授权")
    void registration() {
        assertThat(
                        jdbcTemplate.queryForList(
                                """
                select p.code from sys.auth_permission p where p.module_code='asset' and not p.deprecated
                and p.code in ('asset:label:print','asset:verify:submit','asset:verify:review','asset:quality:view')
                and not exists(select 1 from sys.auth_role_permission rp join sys.auth_role r on r.id=rp.role_id
                where r.builtin and rp.permission_code=p.code)
                """,
                                String.class))
                .containsExactlyInAnyOrder(
                        PRINT, "asset:verify:submit", "asset:verify:review", "asset:quality:view");
    }

    @Test
    @DisplayName("AC-ASSET-005 仅有查看权不能从资产、通用 PDF、预览或移动模型制签")
    void withoutPrint() throws Exception {
        signIn(false, VIEW, LOCATION_VIEW);
        request(submit(EQUIP, SMALL, first), 403);
        request(batch(PDF, Map.of("template", EQUIP, "docIds", List.of(first))), 403);
        request(batch(PDF, Map.of("template", EQUIP, "docIds", List.of(outside))), 403);
        request(render(LOC, location), 403);
        request(render(LOC, UUID.randomUUID()), 403);
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            assertThatThrownBy(() -> print.mobileModel("ASSET_LOCATION", location, LOC))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            ex -> assertThat(ex.status().value()).isEqualTo(403));
        } finally {
            SecurityContextHolder.clearContext();
        }
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-005 任一越界、错类、非标签模板、无查看权、纸型不符或重复均拒绝整批")
    void invalidBatch() throws Exception {
        signIn(true, VIEW);
        request(submit(EQUIP, SMALL, first, outside), 404);
        request(batch(PDF, Map.of("template", EQUIP, "docIds", List.of(first, outside))), 404);
        request(submit(EQUIP, SMALL, first, location), 404);
        request(render("OTHER_LABEL", first), 404);
        request(submit(LOC, LARGE, location), 403);
        request(submit(LOC, LARGE, UUID.randomUUID()), 403);
        request(submit(EQUIP, LARGE, first), 422);
        request(batch(LABELS, Map.of("template", EQUIP, "docIds", List.of(first))), 400);
        request(submit(EQUIP, SMALL, first, first), 422);
        unchanged();
    }

    @Test
    @DisplayName("AC-ASSET-005 两类标签按发布版和选取顺序整批输出，逐件记时、本人下载及失权复核")
    void printed() throws Exception {
        signIn(true, VIEW, LOCATION_VIEW);
        assertThat(new String(request(render(EQUIP, first), 200), StandardCharsets.UTF_8))
                .contains("虚构设备", code(1));
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            assertThat(print.mobileModel("EQUIPMENT", first, EQUIP).model())
                    .containsOnlyKeys("code", "name", "tag", "payload", "nameLength", "tagLength")
                    .containsEntry("payload", "EAM1:EQ:" + code(1));
        } finally {
            SecurityContextHolder.clearContext();
        }
        var job = accept(submit(EQUIP, SMALL, second, first));
        String file =
                complete(job, EQUIP, "EQUIPMENT", List.of(second, first), "虚构设备", code(2), code(1));
        var locJob = accept(submit(LOC, LARGE, location));
        String locFile =
                complete(
                        locJob,
                        LOC,
                        "ASSET_LOCATION",
                        List.of(location),
                        "LOC_" + sequence,
                        "P-26" + sequence,
                        "虚构位置");
        var author = session;
        session = login(users.approverUsername(), users.approverPassword());
        request(get(JOBS + job), 404);
        request(get(file), 404);
        session = author;
        jdbcTemplate.update(
                "update asset.equipment set owner_org_id=? where id=?", otherOrg, first);
        request(get(JOBS + job), 404);
        request(get(file), 404);
        request(get(file).header("Range", "bytes=0-5"), 404);
        request(get(locFile), 200);
        revoke();
        request(get(JOBS + locJob), 404);
        request(get(locFile), 404);
        request(get(locFile).header("Range", "bytes=0-5"), 404);
    }

    @Test
    @DisplayName("AC-ASSET-005 未发布的当前版本不能被预览、提交或用内置样稿替代")
    void unpublished() throws Exception {
        signIn(true, VIEW);
        var version =
                jdbcTemplate.queryForObject(
                        "select current_version_id from sys.prt_template where code=?",
                        UUID.class,
                        EQUIP);
        jdbcTemplate.update(
                "update sys.prt_template_version set status='RETIRED' where id=?", version);
        try {
            request(render(EQUIP, first), 404);
            request(submit(EQUIP, SMALL, first), 404);
            unchanged();
        } finally {
            jdbcTemplate.update(
                    "update sys.prt_template_version set status='PUBLISHED' where id=?", version);
        }
    }

    @Test
    @DisplayName("AC-ASSET-005 通用任务排队后制签授权过期，旧上下文不能执行或查询")
    void expired() throws Exception {
        signIn(true, VIEW);
        var job = accept(batch(PDF, Map.of("template", EQUIP, "docIds", List.of(first, second))));
        jdbcTemplate.update(
                "update sys.auth_user_role set valid_to=current_date-2 where id=?", assignment);
        failed(job);
        request(get(JOBS + job), 404);
        verify(renderer, never()).render(anyList());
    }

    @Test
    @DisplayName("AC-ASSET-005 批次末项排队后移出范围，不能产出前几件")
    void moved() throws Exception {
        signIn(true, VIEW);
        var job = accept(submit(EQUIP, SMALL, first, second));
        jdbcTemplate.update(
                "update asset.equipment set owner_org_id=? where id=?", otherOrg, second);
        failed(job);
        verify(renderer, never()).render(anyList());
    }

    @Test
    @DisplayName("AC-ASSET-005 渲染中撤销制签授权，输出事务拒绝文件、成功日志与审计")
    void revokedDuringRender() throws Exception {
        signIn(true, LOCATION_VIEW);
        var job = accept(submit(LOC, LARGE, location));
        doAnswer(
                        call -> {
                            revoke();
                            return "%PDF-test".getBytes(StandardCharsets.US_ASCII);
                        })
                .when(renderer)
                .render(anyList());
        failed(job);
        verify(renderer).render(anyList());
    }

    @Test
    @DisplayName("AC-ASSET-005 成功审计缺少回执时，整批打印记录、文件绑定及审计写入回滚")
    void missingAuditReceipt() throws Exception {
        signIn(true, VIEW);
        var job = accept(submit(EQUIP, SMALL, first, second));
        doAnswer(
                        call -> {
                            call.callRealMethod();
                            return null;
                        })
                .when(audit)
                .log(argThat(command -> "print.pdf.done".equals(command.action())));
        failed(job);
        verify(audit)
                .log(
                        argThat(
                                command ->
                                        "print.pdf.done".equals(command.action())
                                                && job.equals(command.docId())));
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.file_ref where doc_type='PRINT_JOB' and doc_id=?",
                                Integer.class,
                                job))
                .isZero();
    }

    private void revoke() {
        assertThat(
                        jdbcTemplate.update(
                                "update sys.auth_user_role set revoked_at=current_timestamp where id=?",
                                assignment))
                .isOne();
    }

    private MockHttpServletRequestBuilder render(String template, UUID id) {
        return get("/api/v1/print/render")
                .param("template", template)
                .param("docId", id.toString());
    }

    private MockHttpServletRequestBuilder submit(String template, String paper, UUID... ids) {
        return batch(LABELS, Map.of("template", template, "paper", paper, "docIds", List.of(ids)));
    }

    private MockHttpServletRequestBuilder batch(String path, Object input) {
        return post(path)
                .with(csrf())
                .contentType("application/json")
                .content(objectMapper.writeValueAsString(input));
    }

    private byte[] request(MockHttpServletRequestBuilder req, int expected) throws Exception {
        var result =
                mockMvc.perform(req.session(session))
                        .andExpect(status().is(expected))
                        .andReturn()
                        .getResponse();
        if (expected >= 400)
            assertThat(result.getContentAsString())
                    .doesNotContain(
                            "PRIVATE-LABEL",
                            "EAM1:",
                            first.toString(),
                            outside.toString(),
                            code(1),
                            "虚构泵");
        return result.getContentAsByteArray();
    }

    private UUID accept(MockHttpServletRequestBuilder req) throws Exception {
        var response = objectMapper.readTree(request(req, 202));
        assertThat(response.path("status").asString()).isEqualTo("RUNNING");
        assertThat(queue).hasSize(1);
        return UUID.fromString(response.path("id").asString());
    }

    private String complete(
            UUID job, String template, String docType, List<UUID> ids, String... text)
            throws Exception {
        queue.removeFirst().run();
        var done = objectMapper.readTree(request(get(JOBS + job), 200));
        assertThat(done.path("status").asString()).isEqualTo("DONE");
        var file = UUID.fromString(done.path("fileId").asString());
        var path = "/api/v1/file/files/" + file + "/content";
        try (var pdf = Loader.loadPDF(request(get(path), 200))) {
            assertThat(pdf.getNumberOfPages()).isEqualTo(ids.size());
            assertThat(new PDFTextStripper().getText(pdf).replaceAll("\\s", ""))
                    .containsSubsequence(text)
                    .doesNotContain("PRIVATE-LABEL");
            assertThat(pdf.getPage(0).getMediaBox().getWidth() * 25.4 / 72)
                    .isCloseTo(template.equals(EQUIP) ? 60.0 : 100.0, within(0.6));
        }
        assertThat(
                        jdbcTemplate.queryForList(
                                """
                select l.doc_id from sys.prt_log l join sys.prt_job j on j.file_id=l.file_id
                join sys.prt_template_version v on v.id=j.template_version_id
                where j.id=? and l.template_code=? and l.version_no=v.version_no and v.version_no=7
                and l.doc_type=? and l.output='PDF' and l.printed_by=? and l.file_id=?
                and l.printed_at between j.created_at and j.finished_at
                """,
                                UUID.class,
                                job,
                                template,
                                docType,
                                users.authorUserId(),
                                file))
                .containsExactlyInAnyOrderElementsOf(ids);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.aud_log where action='print.pdf.done' and doc_type='PRINT_JOB' and doc_id=? and operator_id=?",
                                Integer.class,
                                job,
                                users.authorUserId()))
                .isOne();
        return path;
    }

    private void failed(UUID job) {
        queue.removeFirst().run();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.prt_job where id=? and status='FAILED' and file_id is null and finished_at is not null",
                                Integer.class,
                                job))
                .isOne();
        noOutput();
    }

    private void unchanged() {
        assertThat(queue).isEmpty();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.prt_job where created_by=?",
                                Integer.class,
                                users.authorUserId()))
                .isZero();
        noOutput();
    }

    private void noOutput() {
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.prt_log where printed_by=?",
                                Integer.class,
                                users.authorUserId()))
                .isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.file_object where uploader_id=?",
                                Integer.class,
                                users.authorUserId()))
                .isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.aud_log where action='print.pdf.done' and operator_id=?",
                                Integer.class,
                                users.authorUserId()))
                .isZero();
    }
}
