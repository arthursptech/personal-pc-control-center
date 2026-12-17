package com.personalpc.controlcenter;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration(proxyBeanMethods = false)
@EnableWebSocket
class WebSocketConfiguration implements WebSocketConfigurer {
    private final LiveWebSocket live;

    WebSocketConfiguration(LiveWebSocket live) {
        this.live = live;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // The socket uses an explicit API key, independent of browser cookies and proxy origins.
        registry.addHandler(live, "/ws/live").setAllowedOriginPatterns("*");
    }
}
