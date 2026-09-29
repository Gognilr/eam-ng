package com.plant.eam.notify.web;

import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.notify.api.NotifyStreamEvent;
import com.plant.eam.notify.app.NotifyService;
import com.plant.eam.notify.spi.NotifyAppPushGateway;
import java.io.IOException;
import java.security.Principal;
import java.util.UUID;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
public class NotifyWebSocketHandler extends TextWebSocketHandler {

    private static final String REGISTRATION_ATTRIBUTE =
            NotifyWebSocketHandler.class.getName() + ".registration";

    private final NotifyService notifyService;
    private final NotifyAppPushGateway appPush;
    private final ObjectMapper mapper;

    public NotifyWebSocketHandler(
            NotifyService notifyService, NotifyAppPushGateway appPush, ObjectMapper mapper) {
        this.notifyService = notifyService;
        this.appPush = appPush;
        this.mapper = mapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        UUID userId = authenticatedUserId(session.getPrincipal());
        if (userId == null) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        session.getAttributes()
                .put(
                        REGISTRATION_ATTRIBUTE,
                        appPush.register(userId, event -> writeToSession(session, event)));
        try {
            notifyService.replayApp(userId);
        } catch (RuntimeException exception) {
            closeRegistration(session);
            session.close(CloseStatus.SERVER_ERROR);
            throw exception;
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        closeRegistration(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception)
            throws Exception {
        closeRegistration(session);
        if (session.isOpen()) session.close(CloseStatus.SERVER_ERROR);
    }

    private static UUID authenticatedUserId(Principal principal) {
        if (principal instanceof Authentication authentication
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)
                && authentication.getPrincipal() instanceof UserPrincipal user) {
            return user.userId();
        }
        return null;
    }

    private static void closeRegistration(WebSocketSession session) {
        Object registration = session.getAttributes().remove(REGISTRATION_ATTRIBUTE);
        if (registration instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // 会话结束后的清理失败不影响已持久化的通知。
            }
        }
    }

    private boolean writeToSession(WebSocketSession session, NotifyStreamEvent event) {
        if (!session.isOpen()) return false;
        try {
            String payload = mapper.writeValueAsString(event);
            synchronized (session) {
                if (!session.isOpen()) return false;
                session.sendMessage(new TextMessage(payload));
            }
            return true;
        } catch (JacksonException | IOException | IllegalStateException exception) {
            return false;
        }
    }
}
