package com.plant.eam.print.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.plant.eam.print.app.*;
import com.plant.eam.print.infra.OfflinePdfRenderer;
import com.plant.eam.support.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.security.core.context.*;
import org.springframework.test.context.bean.override.mockito.*;

@DemoIntegrationTest
@Import(AC_PRT_001_VersionedModelTest.Provider.class)
class AC_PRT_001_QueuedVersionTest extends DemoScenarioSupport {
    @Autowired PrintService print;
    @Autowired PrintJobs jobs;

    @MockitoBean(name = "applicationTaskExecutor")
    AsyncTaskExecutor executor;

    @MockitoSpyBean OfflinePdfRenderer renderer;

    @Test
    @DisplayName("AC-PRT-001 排队期间发布新版本不静默采用，任务 FAILED 且无结果文件")
    void queuedVersionChangeFails() throws Exception {
        checkVersionChange(false);
    }

    @Test
    @DisplayName("AC-PRT-001 渲染期间发布新版本，输出事务再次复核，不留部分结果或成功打印日志")
    void renderedVersionChangeFails() throws Exception {
        checkVersionChange(true);
    }

    private void checkVersionChange(boolean duringRender) throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "sys:print:edit");
        var session = login(users.authorUsername(), users.authorPassword());
        var doc = createRequest(users, session);
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            var template =
                    print.create(
                            "CONTROLLED_" + UUID.randomUUID().toString().replace("-", ""),
                            "受控版本冻结",
                            "DEMO_REQ",
                            "A4",
                            "PORTRAIT");
            var first = template.versions().getFirst();
            first = print.save(first.id(), first.version(), "<p>{{title}}</p>", "", null, null);
            print.publish(first.id(), first.version());
            var pending = new ArrayList<Runnable>();
            doAnswer(
                            invocation -> {
                                pending.add(invocation.getArgument(0));
                                return null;
                            })
                    .when(executor)
                    .execute(any(Runnable.class));
            var job = jobs.create(template.code(), List.of(doc));
            Runnable publishNext =
                    () -> {
                        var draft = print.newDraft(template.id());
                        print.publish(draft.id(), draft.version());
                    };
            if (duringRender)
                doAnswer(
                                invocation -> {
                                    publishNext.run();
                                    return "%PDF-controlled"
                                            .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                                })
                        .when(renderer)
                        .render(any());
            else publishNext.run();
            pending.removeFirst().run();
            assertThat(jobs.job(job.id()).status()).isEqualTo("FAILED");
            assertThat(jobs.job(job.id()).fileId()).isNull();
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select count(*) from sys.prt_log where doc_id=?",
                                    Integer.class,
                                    doc))
                    .isZero();
            if (!duringRender) verify(renderer, never()).render(any());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
