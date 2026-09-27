package com.plant.eam.notify.web;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.web.BizException;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyMessage;
import com.plant.eam.notify.api.NotifyStreamApi;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/notify")
public class NotifyController {

    private final NotifyApi notifyApi;
    private final NotifyStreamApi notifyStreamApi;
    private final CurrentUserApi currentUserApi;

    public NotifyController(
            NotifyApi notifyApi, NotifyStreamApi notifyStreamApi, CurrentUserApi currentUserApi) {
        this.notifyApi = notifyApi;
        this.notifyStreamApi = notifyStreamApi;
        this.currentUserApi = currentUserApi;
    }

    @GetMapping("/messages")
    @PreAuthorize("isAuthenticated()")
    public MessagePage messages(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        // hardcode-ok: 04-接口设计规范 4.2 规定分页 size 最大 500。
        if (page < 1 || size < 1 || size > 500) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        UUID userId = currentUserApi.current().id();
        List<NotifyMessage> items = notifyApi.messages(userId, page, size);
        return new MessagePage(items, notifyApi.totalMessages(userId), page, size);
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("isAuthenticated()")
    public SseEmitter stream() {
        UUID userId = currentUserApi.current().id();
        SseEmitter emitter = new SseEmitter(0L);
        AtomicReference<AutoCloseable> subscription = new AtomicReference<>();
        try {
            subscription.set(
                    notifyStreamApi.subscribe(
                            userId,
                            event -> {
                                try {
                                    emitter.send(
                                            SseEmitter.event()
                                                    .id(event.id().toString())
                                                    .name(event.type())
                                                    .data(event));
                                } catch (IOException exception) {
                                    emitter.completeWithError(exception);
                                }
                            }));
        } catch (RuntimeException exception) {
            emitter.completeWithError(exception);
        }
        emitter.onCompletion(() -> close(subscription.get()));
        emitter.onTimeout(() -> close(subscription.get()));
        emitter.onError(ignored -> close(subscription.get()));
        return emitter;
    }

    private static void close(AutoCloseable subscription) {
        if (subscription != null) {
            try {
                subscription.close();
            } catch (Exception ignored) {
                // SSE 连接结束后的清理失败不会影响消息持久化。
            }
        }
    }

    public record MessagePage(List<NotifyMessage> items, long total, int page, int size) {}
}
