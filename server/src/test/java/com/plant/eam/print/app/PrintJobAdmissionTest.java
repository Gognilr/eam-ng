package com.plant.eam.print.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.file.api.*;
import com.plant.eam.print.api.*;
import com.plant.eam.print.infra.OfflinePdfRenderer;
import java.time.*;
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.ObjectMapper;

class PrintJobAdmissionTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID job = UUID.randomUUID();
    private final UUID doc = UUID.randomUUID();
    private final UUID version = UUID.randomUUID();
    private final UUID output = UUID.randomUUID();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PrintService print = mock(PrintService.class);
    private final OfflinePdfRenderer renderer = mock(OfflinePdfRenderer.class);
    private final FileApi files = mock(FileApi.class);
    private final PrintJobOwner owner = mock(PrintJobOwner.class);
    private final AuditApi audit = mock(AuditApi.class);
    private final AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
    private final MaintenanceGate gate = mock(MaintenanceGate.class);
    private final AtomicInteger leases = new AtomicInteger();
    private final AtomicReference<Runnable> queued = new AtomicReference<>();
    private PrintJobs service;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                new UserPrincipal(actor, null, null, "fixture", false, List.of()),
                                null,
                                List.of()));
        var parameters = mock(ParamApi.class);
        when(parameters.requiredInteger("print.pdf.max-batch-size")).thenReturn(2);
        var ids = mock(Ids.class);
        when(ids.newId()).thenReturn(job);
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(owner.canAccess(actor, job)).thenReturn(true);
        when(print.model("fixture", doc))
                .thenReturn(
                        new PrintModelView(
                                "fixture",
                                version,
                                1,
                                "fixture",
                                doc,
                                "A4",
                                "PORTRAIT",
                                "",
                                "",
                                Map.of(),
                                ""));
        when(renderer.render(anyList())).thenReturn(new byte[] {1, 2, 3});
        when(files.upload(any(), eq("PRINT_PDF")))
                .thenReturn(
                        new FileInfo(output, "fixture.pdf", "application/pdf", "PRINT_PDF", null));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), eq(UUID.class), any(Object[].class)))
                .thenReturn(version);
        when(jdbc.query(
                        anyString(),
                        org.mockito.ArgumentMatchers.<RowMapper<PrintJobView>>any(),
                        any(Object[].class)))
                .thenReturn(List.of(new PrintJobView(job, "RUNNING", 0, null, null, null)));
        when(gate.tryAcquireWrite())
                .thenAnswer(
                        invocation -> {
                            leases.incrementAndGet();
                            AtomicBoolean closed = new AtomicBoolean();
                            return (MaintenanceGate.Admission)
                                    () -> {
                                        if (closed.compareAndSet(false, true))
                                            leases.decrementAndGet();
                                    };
                        });
        doAnswer(
                        invocation -> {
                            queued.set(invocation.getArgument(0));
                            return null;
                        })
                .when(executor)
                .execute(any(Runnable.class));
        service =
                new PrintJobs(
                        jdbc,
                        print,
                        renderer,
                        files,
                        owner,
                        parameters,
                        ids,
                        Clock.fixed(Instant.parse("2026-10-01T00:00:00Z"), ZoneOffset.UTC),
                        new ObjectMapper(),
                        audit,
                        executor,
                        manager,
                        gate);
    }

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    private void create() {
        service.create("fixture", List.of(doc));
    }

    private void assertFailedAndReleased() {
        verify(jdbc).update(contains("status='FAILED'"), any(Object[].class));
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-405 维护封闭零记录创建零后台提交")
    void closedGateRejects() {
        doReturn(null).when(gate).tryAcquireWrite();
        assertThatThrownBy(this::create).isInstanceOf(BizException.class);
        verifyNoInteractions(jdbc, executor, renderer, files, audit);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-405 排队至渲染上传日志审计结束持有准入")
    void successHoldsLeaseThroughAudit() {
        create();
        assertThat(leases).hasValue(1);
        when(renderer.render(anyList()))
                .thenAnswer(
                        invocation -> {
                            assertThat(leases).hasValue(1);
                            return new byte[] {1, 2, 3};
                        });
        when(files.upload(any(), eq("PRINT_PDF")))
                .thenAnswer(
                        invocation -> {
                            assertThat(leases).hasValue(1);
                            return new FileInfo(
                                    output, "fixture.pdf", "application/pdf", "PRINT_PDF", null);
                        });
        doAnswer(
                        invocation -> {
                            assertThat(leases).hasValue(1);
                            return null;
                        })
                .when(audit)
                .log(any());
        queued.get().run();
        verify(files).attachPrivate(output, "PRINT_JOB", job, "PRINT_PDF");
        verify(jdbc).update(contains("status='DONE'"), any(Object[].class));
        verify(audit).log(any());
        assertThat(leases).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"render", "upload", "log", "audit"})
    @DisplayName("Q-405 渲染文件日志审计异常各自记录失败并释放")
    void pipelineFailuresRelease(String step) {
        create();
        var failure = new IllegalStateException("测试阶段失败");
        switch (step) {
            case "render" -> when(renderer.render(anyList())).thenThrow(failure);
            case "upload" -> when(files.upload(any(), eq("PRINT_PDF"))).thenThrow(failure);
            case "log" ->
                    when(jdbc.update(startsWith("insert into sys.prt_log"), any(Object[].class)))
                            .thenThrow(failure);
            case "audit" -> doThrow(failure).when(audit).log(any());
            default -> throw new AssertionError("未知测试阶段");
        }
        queued.get().run();
        assertFailedAndReleased();
    }

    @Test
    @DisplayName("Q-405 创建记录失败不提交且释放")
    void createFailureReleases() {
        var failure = new IllegalStateException("测试创建失败");
        when(jdbc.update(startsWith("insert into sys.prt_job"), any(Object[].class)))
                .thenThrow(failure);
        assertThatThrownBy(this::create).isSameAs(failure);
        verifyNoInteractions(executor, renderer, files);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-405 执行器拒绝记录失败并释放")
    void rejectionReleases() {
        doThrow(new RejectedExecutionException("测试拒绝")).when(executor).execute(any(Runnable.class));
        create();
        assertFailedAndReleased();
        verifyNoInteractions(renderer, files);
    }

    @Test
    @DisplayName("Q-405 模板版本变化拒绝上传并释放")
    void templateChangeRejects() {
        create();
        when(jdbc.queryForObject(anyString(), eq(UUID.class), any(Object[].class)))
                .thenReturn(UUID.randomUUID());
        queued.get().run();
        assertFailedAndReleased();
        verifyNoInteractions(files);
    }

    @Test
    @DisplayName("Q-405 排队后对象撤权零渲染并释放")
    void revokedObjectRejects() {
        create();
        when(owner.canAccess(actor, job)).thenReturn(false);
        queued.get().run();
        assertFailedAndReleased();
        verifyNoInteractions(renderer, files);
    }

    @Test
    @DisplayName("Q-405 失败记录再次抛错仍释放并保留异常")
    void failedStateWriteReleases() {
        create();
        when(renderer.render(anyList())).thenThrow(new IllegalStateException("测试渲染失败"));
        var failure = new IllegalArgumentException("测试失败记录异常");
        when(jdbc.update(contains("status='FAILED'"), any(Object[].class))).thenThrow(failure);
        assertThatThrownBy(() -> queued.get().run()).isSameAs(failure);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-405 渲染Error退出仍释放并保留原Error")
    void errorReleases() {
        create();
        var failure = new AssertionError("测试渲染错误");
        when(renderer.render(anyList())).thenThrow(failure);
        assertThatThrownBy(() -> queued.get().run()).isSameAs(failure);
        assertThat(leases).hasValue(0);
    }
}
