package com.plant.eam.notify.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.common.web.ProblemDetailsAdvice;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.notify.api.NotifyStreamEvent;
import com.plant.eam.notify.app.NotifyService;
import jakarta.servlet.AsyncEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

class NotifyStreamLifecycleTest {

    private final UUID userId = UUID.randomUUID();
    private final NotifyService service = mock(NotifyService.class);
    private final AtomicInteger closeCount = new AtomicInteger();
    private Consumer<NotifyStreamEvent> listener;

    private MockMvc mvc() {
        var controller =
                new NotifyController(
                        service,
                        (id, consumer) -> {
                            assertThat(id).isEqualTo(userId);
                            listener = consumer;
                            return closeCount::incrementAndGet;
                        },
                        () -> new CurrentUser(userId, "test", null, null, false, List.of()),
                        service);
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ProblemDetailsAdvice())
                .build();
    }

    @Test
    @DisplayName("通知流已写入后客户端断开：错误与完成回调只退订一次，不追加 JSON")
    void disconnectAfterFirstEventReleasesSubscriptionOnce() throws Exception {
        var mvc = mvc();
        var stream =
                mvc.perform(get("/api/v1/notify/stream").accept(MediaType.TEXT_EVENT_STREAM))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        listener.accept(
                new NotifyStreamEvent(
                        "notify.message",
                        UUID.randomUUID(),
                        OffsetDateTime.parse("2026-01-01T00:00:00Z"),
                        Map.of()));
        assertThat(stream.getResponse().isCommitted()).isTrue();
        byte[] firstEvent = stream.getResponse().getContentAsByteArray();
        assertThat(firstEvent).isNotEmpty();

        var context = (MockAsyncContext) stream.getRequest().getAsyncContext();
        var error = new AsyncEvent(context, new IOException("Broken pipe"));
        for (var callback : context.getListeners()) callback.onError(error);
        assertThat(closeCount.get()).isOne();

        var end = mvc.perform(asyncDispatch(stream)).andExpect(status().isOk()).andReturn();
        assertThat(end.getResolvedException()).isInstanceOf(AsyncRequestNotUsableException.class);
        assertThat(end.getResponse().getContentAsByteArray()).isEqualTo(firstEvent);
        assertThat(closeCount.get()).isOne();
    }

    @Test
    @DisplayName("通知流建立时补发出错：释放订阅，仍返回脱敏的 COMMON-500")
    void replayFailureBeforeStreamingUsesProblemDetail() throws Exception {
        doThrow(new IllegalStateException("private detail")).when(service).replayBrowser(userId);
        var failure =
                mvc().perform(get("/api/v1/notify/stream").accept(MediaType.TEXT_EVENT_STREAM))
                        .andExpect(request().asyncNotStarted())
                        .andExpect(status().isInternalServerError())
                        .andExpect(jsonPath("$.code").value("COMMON-500"))
                        .andReturn();
        assertThat(failure.getResponse().getContentAsString()).doesNotContain("private detail");
        assertThat(closeCount.get()).isOne();
    }

    @Test
    @DisplayName("普通通知接口的 I/O 错误仍返回 COMMON-500")
    void regularJsonFailureIsNotTreatedAsDisconnect() throws Exception {
        when(service.messages(userId, 1, 20, false, null))
                .thenThrow(new UncheckedIOException(new IOException("Broken pipe")));
        mvc().perform(get("/api/v1/notify/messages").param("unread", "false"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("COMMON-500"));
    }
}
