package com.plant.eam.notify.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class NotifyWebSocketConfiguration implements WebSocketConfigurer {

    private final NotifyWebSocketHandler handler;

    public NotifyWebSocketConfiguration(NotifyWebSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/mapi/v1/ws");
    }
}
