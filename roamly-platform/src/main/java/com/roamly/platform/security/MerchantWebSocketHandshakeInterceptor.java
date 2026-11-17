package com.roamly.platform.security;

import com.roamly.api.merchant.MerchantAuthority;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

/** 握手时同步回查merchant权威会话，不信任Gateway或Redis中的业务状态。 */
public final class MerchantWebSocketHandshakeInterceptor implements HandshakeInterceptor {
    static final String MERCHANT_ID = "merchantAccountId";
    public static final String SHOP_ID = "shopId";
    private final MerchantAuthorityService authority;

    /** 创建始终回查商户权威身份的握手校验器。 */
    public MerchantWebSocketHandshakeInterceptor(MerchantAuthorityService authority) {
        this.authority = authority;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
            WebSocketHandler handler, Map<String, Object> attributes) {
        try {
            MerchantAuthority current = authority.current(
                request.getHeaders().getOrDefault(HttpHeaders.AUTHORIZATION, List.of()),
                request.getHeaders().getFirst("X-Roamly-Request-Id"),
                request.getHeaders().getFirst("traceparent"));
            if (!"ACTIVE".equals(current.status()) || current.shopId() == null
                    || !current.shopId().matches("[1-9][0-9]{0,18}")) return false;
            attributes.put(MERCHANT_ID, current.id());
            attributes.put(SHOP_ID, current.shopId());
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
            WebSocketHandler handler, Exception exception) { }
}
