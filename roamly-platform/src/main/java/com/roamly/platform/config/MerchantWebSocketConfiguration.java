package com.roamly.platform.config;

import com.roamly.platform.realtime.MerchantWebSocketHandler;
import com.roamly.platform.realtime.MerchantWebSocketSessionRegistry;
import com.roamly.platform.security.MerchantAuthorityService;
import com.roamly.platform.security.MerchantWebSocketHandshakeInterceptor;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** 注册单体兼容的商户WebSocket公开协议。 */
@Configuration
@EnableWebSocket
public class MerchantWebSocketConfiguration implements WebSocketConfigurer {
    private final MerchantWebSocketSessionRegistry sessions;
    private final MerchantAuthorityService authority;

    public MerchantWebSocketConfiguration(MerchantWebSocketSessionRegistry sessions,
            MerchantAuthorityService authority) {
        this.sessions = sessions;
        this.authority = authority;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(new MerchantWebSocketHandler(sessions), "/v1/merchant/ws")
            .addInterceptors(new MerchantWebSocketHandshakeInterceptor(authority))
            .setAllowedOriginPatterns("*");
    }
}
