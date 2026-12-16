package com.plant.eam.notify.web;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.notify.api.NotifyApi;
import com.plant.eam.notify.api.NotifyMessage;
import com.plant.eam.notify.api.NotifyPreference;
import com.plant.eam.notify.api.NotifyStreamApi;
import com.plant.eam.notify.app.NotifyService;
import io.swagger.v3.oas.annotations.Operation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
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
    private final NotifyService notifyService;

    public NotifyController(
            NotifyApi notifyApi,
            NotifyStreamApi notifyStreamApi,
            CurrentUserApi currentUserApi,
            NotifyService notifyService) {
        this.notifyApi = notifyApi;
        this.notifyStreamApi = notifyStreamApi;
        this.currentUserApi = currentUserApi;
        this.notifyService = notifyService;
    }

    @GetMapping("/messages")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "notify_message_list", summary = "分页查询当前用户的通知")
    public MessagePage messages(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Boolean unread,
            @RequestParam(required = false) String category) {
        // hardcode-ok: 04-接口设计规范 4.2 规定分页 size 最大 500。
        if (page < 1 || size < 1 || size > 500) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        UUID userId = currentUserApi.current().id();
        List<NotifyMessage> items = notifyApi.messages(userId, page, size, unread, category);
        return new MessagePage(
                items, notifyApi.totalMessages(userId, unread, category), page, size);
    }

    @PostMapping("/messages/{id}/actions/read")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "notify_message_read", summary = "标记通知为已读")
    public ResponseEntity<Void> read(@PathVariable UUID id) {
        notifyApi.markRead(currentUserApi.current().id(), id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/messages/{id}/actions/ack")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "notify_message_ack", summary = "确认紧急通知")
    public ResponseEntity<Void> acknowledge(@PathVariable UUID id) {
        notifyApi.acknowledge(currentUserApi.current().id(), id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/messages/actions/read-all")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "notify_message_read_all", summary = "将当前用户的通知全部标记为已读")
    public ResponseEntity<Void> readAll() {
        notifyApi.markAllRead(currentUserApi.current().id());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/prefs")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "notify_preferences_get", summary = "查询当前用户的通知设置")
    public List<NotifyPreference> preferences() {
        return notifyApi.preferences(currentUserApi.current().id());
    }

    @PutMapping("/prefs")
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "notify_preferences_update", summary = "保存当前用户的通知设置")
    public ResponseEntity<Void> savePreferences(@RequestBody List<NotifyPreference> preferences) {
        notifyApi.savePreferences(currentUserApi.current().id(), preferences);
        return ResponseEntity.noContent().build();
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("isAuthenticated()")
    @Operation(operationId = "notify_stream_subscribe", summary = "订阅当前用户通知的 SSE 流")
    public SseEmitter stream() {
        UUID userId = currentUserApi.current().id();
        SseEmitter emitter = new SseEmitter(0L);
        AtomicReference<AutoCloseable> subscription = new AtomicReference<>();
        Runnable unsubscribe = () -> close(subscription.getAndSet(null));
        emitter.onCompletion(unsubscribe);
        emitter.onTimeout(unsubscribe);
        emitter.onError(ignored -> unsubscribe.run());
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
                                // 容器负责异步错误派发；仍须让投递层知道写入失败。
                                unsubscribe.run();
                                throw new UncheckedIOException(exception);
                            }
                        }));
        try {
            notifyService.replayBrowser(userId);
        } catch (RuntimeException exception) {
            // 尚未把 emitter 交给 MVC，不能依赖异步完成回调释放订阅。
            unsubscribe.run();
            throw exception;
        }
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
