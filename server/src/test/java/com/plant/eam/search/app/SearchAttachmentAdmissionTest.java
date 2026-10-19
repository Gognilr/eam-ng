package com.plant.eam.search.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.MaintenanceGate;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.search.api.*;
import com.plant.eam.search.infra.AttachmentTextExtractor;
import com.plant.eam.search.spi.SearchSourceProvider;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class SearchAttachmentAdmissionTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID file = UUID.randomUUID();
    private final SearchDocument document =
            new SearchDocument(
                    "fixture",
                    UUID.randomUUID(),
                    "测试",
                    "",
                    null,
                    null,
                    null,
                    "PRIVATE",
                    OffsetDateTime.parse("2026-10-01T00:00:00Z"));
    private final SearchSourceProvider source = mock(SearchSourceProvider.class);
    private final AttachmentTextExtractor extractor = mock(AttachmentTextExtractor.class);
    private final SearchIndexApi index = mock(SearchIndexApi.class);
    private final AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
    private final MaintenanceGate gate = mock(MaintenanceGate.class);
    private final AtomicInteger leases = new AtomicInteger();
    private final AtomicReference<Runnable> queued = new AtomicReference<>();
    private SearchAttachmentIndexer service;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                new UserPrincipal(actor, null, null, "fixture", false, List.of()),
                                null,
                                List.of()));
        when(source.docType()).thenReturn("fixture");
        when(source.canRead(actor, document.docId())).thenReturn(true);
        when(extractor.extract(file)).thenReturn("测试正文");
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
        service = new SearchAttachmentIndexer(List.of(source), extractor, index, executor, gate);
    }

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Q-403 封闭闸门零提交零提取零索引")
    void closedGateRejectsBeforeSubmission() {
        doReturn(null).when(gate).tryAcquireWrite();
        assertThatThrownBy(() -> service.indexAttachment(document, file))
                .isInstanceOf(BizException.class);
        verifyNoInteractions(executor, extractor, index);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-403 缺少可信对象来源不获取准入")
    void missingSourceRejects() {
        service = new SearchAttachmentIndexer(List.of(), extractor, index, executor, gate);
        assertThatThrownBy(() -> service.indexAttachment(document, file))
                .isInstanceOf(BizException.class);
        verifyNoInteractions(gate, executor, extractor, index);
    }

    @Test
    @DisplayName("Q-403 排队保留准入，实际写入结束释放后才通知订阅者")
    void queueAndCompletionOrder() {
        var future = service.indexAttachment(document, file).toCompletableFuture();
        assertThat(leases).hasValue(1);
        assertThat(future).isNotDone();
        AtomicInteger observed = new AtomicInteger(-1);
        future.thenRun(() -> observed.set(leases.get()));
        doAnswer(
                        invocation -> {
                            assertThat(leases).hasValue(1);
                            return null;
                        })
                .when(index)
                .upsert(any());
        queued.get().run();
        assertThat(future).isCompleted();
        assertThat(observed).hasValue(0);
        verify(index)
                .upsert(
                        argThat(
                                value ->
                                        value.docId().equals(document.docId())
                                                && value.body().equals("测试正文")));
    }

    @Test
    @DisplayName("Q-403 排队后撤销对象范围零提取与索引并释放")
    void revocationBeforeWorker() {
        var future = service.indexAttachment(document, file).toCompletableFuture();
        when(source.canRead(actor, document.docId())).thenReturn(false);
        queued.get().run();
        assertThat(future).isCompletedExceptionally();
        assertThat(leases).hasValue(0);
        verifyNoInteractions(extractor, index);
    }

    @Test
    @DisplayName("Q-403 提取后再撤权不写索引")
    void revocationAfterExtraction() {
        when(source.canRead(actor, document.docId())).thenReturn(true, true, false);
        var future = service.indexAttachment(document, file).toCompletableFuture();
        queued.get().run();
        assertThat(future).isCompletedExceptionally();
        assertThat(leases).hasValue(0);
        verify(extractor).extract(file);
        verifyNoInteractions(index);
    }

    @Test
    @DisplayName("Q-403 提取失败释放后才通知失败订阅者")
    void failureCompletionOrder() {
        when(extractor.extract(file)).thenThrow(new IllegalStateException("测试提取失败"));
        var future = service.indexAttachment(document, file).toCompletableFuture();
        AtomicInteger observed = new AtomicInteger(-1);
        future.whenComplete((value, failure) -> observed.set(leases.get()));
        queued.get().run();
        assertThat(future).isCompletedExceptionally();
        assertThat(observed).hasValue(0);
        verifyNoInteractions(index);
    }

    @Test
    @DisplayName("Q-403 执行器拒绝释放准入并返回失败而无后台执行")
    void rejectedSubmissionReleases() {
        doThrow(new RejectedExecutionException("测试拒绝")).when(executor).execute(any(Runnable.class));
        assertThat(service.indexAttachment(document, file).toCompletableFuture())
                .isCompletedExceptionally();
        assertThat(leases).hasValue(0);
        verifyNoInteractions(extractor, index);
    }

    @Test
    @DisplayName("Q-403 取消Future不代表真实工作线程退出，不提前释放")
    void cancellationWaitsForActualWorkerExit() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        doAnswer(
                        invocation -> {
                            entered.countDown();
                            assertThat(finish.await(10, TimeUnit.SECONDS)).isTrue();
                            return null;
                        })
                .when(index)
                .upsert(any());
        var future = service.indexAttachment(document, file).toCompletableFuture();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker =
                new Thread(
                        () -> {
                            try {
                                queued.get().run();
                            } catch (Throwable ex) {
                                failure.set(ex);
                            }
                        });
        worker.start();
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(future.cancel(true)).isTrue();
            assertThat(leases).hasValue(1);
        } finally {
            finish.countDown();
            worker.join(10000);
        }
        assertThat(worker.isAlive()).isFalse();
        assertThat(failure).hasValue(null);
        assertThat(leases).hasValue(0);
    }

    @Test
    @DisplayName("Q-403 后台Error传播且真实退出释放准入")
    void errorReleasesWithoutSwallowing() {
        var failure = new AssertionError("测试提取错误");
        when(extractor.extract(file)).thenThrow(failure);
        service.indexAttachment(document, file);
        assertThatThrownBy(() -> queued.get().run()).isSameAs(failure);
        assertThat(leases).hasValue(0);
        verifyNoInteractions(index);
    }
}
