package com.plant.eam.notify.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.notify.app.NotifyService;
import com.plant.eam.notify.spi.NotifyAppPushGateway;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.ObjectMapper;

class NotifyWebSocketHandlerTest {

    @Test
    void rejectsSessionsWithoutAnEamUserPrincipal() throws Exception {
        NotifyService service = mock(NotifyService.class);
        NotifyAppPushGateway appPush = mock(NotifyAppPushGateway.class);
        WebSocketSession session = mock(WebSocketSession.class);
        Authentication authentication =
                new UsernamePasswordAuthenticationToken("anonymous", null, List.of());
        when(session.getPrincipal()).thenReturn(authentication);

        new NotifyWebSocketHandler(service, appPush, mock(ObjectMapper.class))
                .afterConnectionEstablished(session);

        verify(session).close(CloseStatus.POLICY_VIOLATION);
        verifyNoInteractions(service, appPush);
    }

    @Test
    void registersTheAuthenticatedUserAndReplaysOnlyThatUsersAppMessages() throws Exception {
        NotifyService service = mock(NotifyService.class);
        NotifyAppPushGateway appPush = mock(NotifyAppPushGateway.class);
        WebSocketSession session = mock(WebSocketSession.class);
        UUID userId = UUID.randomUUID();
        UserPrincipal user = new UserPrincipal(userId, null, null, "notify-test", false, List.of());
        Authentication authentication =
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
        when(session.getPrincipal()).thenReturn(authentication);
        when(session.getAttributes()).thenReturn(new HashMap<>());
        when(appPush.register(eq(userId), any())).thenReturn(() -> {});

        new NotifyWebSocketHandler(service, appPush, mock(ObjectMapper.class))
                .afterConnectionEstablished(session);

        verify(appPush).register(eq(userId), any());
        verify(service).replayApp(userId);
        verify(session, never()).close(CloseStatus.POLICY_VIOLATION);
    }
}
