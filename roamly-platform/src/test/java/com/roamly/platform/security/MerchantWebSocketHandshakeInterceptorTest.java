package com.roamly.platform.security;

import com.roamly.platform.exception.BusinessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.api.merchant.MerchantAuthority;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;

class MerchantWebSocketHandshakeInterceptorTest {
    @Test
    void acceptsOnlyActiveMerchantWithShopAndStoresMinimalIdentity() {
        MerchantAuthorityService authority = mock(MerchantAuthorityService.class);
        when(authority.current(anyList(), any(), any())).thenReturn(new MerchantAuthority(
            "8", "VERIFIER", "ACTIVE", "9007199254740993", List.of("REDEMPTION_VERIFY")));
        var interceptor = new MerchantWebSocketHandshakeInterceptor(authority);
        var attributes = new HashMap<String, Object>();

        assertTrue(interceptor.beforeHandshake(request("Bearer merchant-token"),
            mock(ServerHttpResponse.class), mock(WebSocketHandler.class), attributes));
        assertEquals("8", attributes.get(MerchantWebSocketHandshakeInterceptor.MERCHANT_ID));
        assertEquals("9007199254740993", attributes.get(MerchantWebSocketHandshakeInterceptor.SHOP_ID));
    }

    @Test
    void rejectsInactiveMissingShopOrUnavailableAuthority() {
        MerchantAuthorityService authority = mock(MerchantAuthorityService.class);
        var interceptor = new MerchantWebSocketHandshakeInterceptor(authority);
        when(authority.current(anyList(), any(), any())).thenReturn(
            new MerchantAuthority("8", "VISITOR", "NOT_APPLIED", null, List.of()));
        assertFalse(interceptor.beforeHandshake(request("Bearer merchant-token"),
            mock(ServerHttpResponse.class), mock(WebSocketHandler.class), new HashMap<>()));

        when(authority.current(anyList(), any(), any())).thenThrow(
            new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "暂不可用"));
        assertFalse(interceptor.beforeHandshake(request("Bearer merchant-token"),
            mock(ServerHttpResponse.class), mock(WebSocketHandler.class), new HashMap<>()));
    }

    private ServerHttpRequest request(String authorization) {
        ServerHttpRequest request = mock(ServerHttpRequest.class);
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.AUTHORIZATION, authorization);
        headers.add("X-Roamly-Request-Id", "request-1");
        headers.add("traceparent", "00-11111111111111111111111111111111-2222222222222222-01");
        when(request.getHeaders()).thenReturn(headers);
        return request;
    }
}
