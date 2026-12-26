package com.plant.eam.print.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.config.api.ParamApi;
import com.plant.eam.print.api.PrintJobView;
import com.plant.eam.print.infra.OfflinePdfRenderer;
import com.plant.eam.support.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@DemoIntegrationTest
@Import({
    AC_PRT_001_VersionedModelTest.Provider.class,
    AC_PRT_001_ResultDownloadTest.FixedTime.class
})
class AC_PRT_001_ResultDownloadTest extends DemoScenarioSupport {
    private static final String DAYS = "print.pdf.download-days";
    private static final String FILE = "/api/v1/file/files/{id}/content";
    private static final String JOB = "/api/v1/print/jobs/{id}";
    private static final byte[] PDF = "%PDF-1.4\ncontrolled".getBytes(StandardCharsets.US_ASCII);

    @MockitoBean(name = "applicationTaskExecutor")
    AsyncTaskExecutor executor;

    @MockitoBean OfflinePdfRenderer renderer;
    @Autowired ParamApi parameters;

    @Autowired
    @Qualifier("defaultParameterSeedRunner")
    ApplicationRunner parameterSeed;

    private MockHttpSession session;
    private String request;
    private PrintJobView done;

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedTime {
        @Bean
        @Primary
        Clock downloadClock() {
            return Clock.fixed(Instant.parse("2026-12-26T04:15:30Z"), ZoneId.of("Asia/Shanghai"));
        }
    }

    @BeforeEach
    void prepare() throws Exception {
        var users = createDemoUsers();
        session = login(users.authorUsername(), users.authorPassword());
        UUID doc = createRequest(users, session);
        String code = "TEST_" + UUID.randomUUID().toString().replace("-", "");
        var template =
                jdbcTemplate.queryForObject(
                        "insert into sys.prt_template(code,name,doc_type,paper) values(?,'虚构单据','DEMO_REQ','A4') returning id",
                        UUID.class,
                        code);
        jdbcTemplate.update(
                """
                with v as (
                    insert into sys.prt_template_version(template_id,version_no,status,html,published_at)
                    values(?,1,'PUBLISHED','<p>{{title}}</p>',?) returning id,template_id
                )
                update sys.prt_template t set current_version_id=v.id from v where t.id=v.template_id
                """,
                template,
                OffsetDateTime.now(clock));
        request = objectMapper.writeValueAsString(Map.of("template", code, "docIds", List.of(doc)));
        when(renderer.render(anyList())).thenReturn(PDF);
        doAnswer(
                        call -> {
                            call.getArgument(0, Runnable.class).run();
                            return null;
                        })
                .when(executor)
                .execute(any(Runnable.class));
        done = generate();
    }

    private PrintJobView generate() throws Exception {
        var result =
                mockMvc.perform(
                                post("/api/v1/print/pdf")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(request))
                        .andExpect(status().isAccepted())
                        .andExpect(jsonPath("$.status").value("DONE"))
                        .andReturn();
        return objectMapper.readValue(
                result.getResponse().getContentAsByteArray(), PrintJobView.class);
    }

    // 只移动虚构任务的时间，登录会话和人员授权保持有效。创建时间特意早于成功时间。
    private void setResult(String status, OffsetDateTime finished) {
        assertThat(
                        jdbcTemplate.update(
                                "update sys.prt_job set created_at=?,status=?,finished_at=? where id=?",
                                done.finishedAt().minusDays(10),
                                status,
                                finished,
                                done.id()))
                .isOne();
    }

    private void hidden(MockHttpServletRequestBuilder read) throws Exception {
        var result =
                mockMvc.perform(read.session(session))
                        .andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.code").value("COMMON-404"))
                        .andReturn();
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("%PDF-", "PRINT_JOB", "print.pdf", done.id().toString(), "过期");
    }

    @Test
    @DisplayName("AC-PRT-001 Q-677 成功满七天即拒绝整件、分段及缩略图，保留历史，另行生成不续旧件")
    void expiresAtSevenDays() throws Exception {
        var expiryBoundary = done.finishedAt().minusDays(7);
        UUID file = done.fileId();
        setResult("DONE", expiryBoundary.plusNanos(1000));
        mockMvc.perform(get(FILE, file).session(session))
                .andExpect(status().isOk())
                .andExpect(content().bytes(PDF));
        mockMvc.perform(get(FILE, file).header("Range", "bytes=0-4").session(session))
                .andExpect(status().isPartialContent())
                .andExpect(content().string("%PDF-"));
        setResult("DONE", expiryBoundary);
        var retained = history();
        hidden(get(FILE, file));
        hidden(get(FILE, file).header("Range", "bytes=0-4"));
        hidden(get(FILE, file).header("Range", "bytes=bad"));
        hidden(get("/api/v1/file/files/{id}/thumbnail", file));
        mockMvc.perform(get(JOB, done.id()).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.fileId").value(file.toString()));
        assertThat(history()).isEqualTo(retained);
        verify(renderer).render(anyList());
        setResult("DONE", expiryBoundary.minusNanos(1000));
        hidden(get(FILE, file));
        var fresh = generate();
        assertThat(fresh.id()).isNotEqualTo(done.id());
        assertThat(fresh.fileId()).isNotEqualTo(file);
        mockMvc.perform(get(FILE, fresh.fileId()).session(session))
                .andExpect(status().isOk())
                .andExpect(content().bytes(PDF));
        hidden(get(FILE, file));
        assertThat(history()).isEqualTo(retained);
    }

    private Map<String, Object> history() {
        return jdbcTemplate.queryForMap(
                """
                select j.status,j.version,j.file_id,o.blob_id,r.id as ref,l.id as log,a.id as audit
                from sys.prt_job j join sys.file_object o on o.id=j.file_id and o.status='ACTIVE'
                join sys.file_blob b on b.id=o.blob_id and b.status='ACTIVE'
                join sys.file_ref r on r.file_id=o.id and r.doc_type='PRINT_JOB' and r.doc_id=j.id and not r.removed
                join sys.prt_log l on l.file_id=o.id
                join sys.aud_log a on a.doc_id=j.id and a.action='print.pdf.done'
                where j.id=?
                """,
                done.id());
    }

    @Test
    @DisplayName("AC-PRT-001 Q-677 已绑定文件不能替代成功状态、结果编号和有效完成时间")
    void requiresSuccessfulResult() throws Exception {
        var file = done.fileId();
        for (String status : List.of("RUNNING", "FAILED")) {
            setResult(status, done.finishedAt());
            hidden(get(FILE, file));
        }
        setResult("DONE", null);
        hidden(get(FILE, file));
        setResult("DONE", done.finishedAt().plusSeconds(1));
        hidden(get(FILE, file));
        setResult("DONE", done.finishedAt());
        jdbcTemplate.update("update sys.prt_job set file_id=null where id=?", done.id());
        hidden(get(FILE, file));
    }

    @Test
    @DisplayName("AC-PRT-001 Q-677 下载期限取内置参数，缩短期限立即生效，无效值不放行")
    void configuredWindow() throws Exception {
        assertThat(parameters.requiredInteger(DAYS)).isEqualTo(7);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select value=default_value and value_type='INTEGER' and module_code='print' from sys.cfg_param where code=?",
                                Boolean.class,
                                DAYS))
                .isTrue();
        setResult("DONE", done.finishedAt().minusDays(1));
        try {
            jdbcTemplate.update("update sys.cfg_param set value='1' where code=?", DAYS);
            parameterSeed.run(new DefaultApplicationArguments());
            assertThat(parameters.requiredInteger(DAYS)).isOne();
            hidden(get(FILE, done.fileId()));
            for (String value : List.of("0", "invalid")) {
                jdbcTemplate.update("update sys.cfg_param set value=? where code=?", value, DAYS);
                hidden(get(FILE, done.fileId()));
            }
        } finally {
            jdbcTemplate.update("update sys.cfg_param set value=default_value where code=?", DAYS);
        }
    }
}
