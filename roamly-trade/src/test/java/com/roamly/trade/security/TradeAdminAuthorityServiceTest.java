package com.roamly.trade.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.clients.identity.IdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 固定交易管理入口的实时管理员权限与失败关闭语义。 */
class TradeAdminAuthorityServiceTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";
    private final IdentityClient identity = mock(IdentityClient.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    @Test void forwardsBearerAndContextForTradeReadPermission() {
        prepareRequest();
        var expected = new AdminAuthority("7", "FINANCE", List.of("TRADE_READ"));
        when(identity.adminSession("Bearer admin-token", "TRADE_READ",
                "request-trade-admin", TRACE)).thenReturn(expected);

        assertEquals(expected, new TradeAdminAuthorityService(identity, request).current());
    }

    @Test void rejectsMissingBearerAndAuthorityWithoutPermission() {
        when(request.getHeaders("Authorization")).thenReturn(Collections.emptyEnumeration());
        assertEquals("UNAUTHORIZED", assertThrows(BusinessException.class,
                () -> new TradeAdminAuthorityService(identity, request).current()).code());

        prepareRequest();
        when(identity.adminSession("Bearer admin-token", "TRADE_READ",
                "request-trade-admin", TRACE))
                .thenReturn(new AdminAuthority("7", "MERCHANT_REVIEWER", List.of()));
        BusinessException forbidden = assertThrows(BusinessException.class,
                () -> new TradeAdminAuthorityService(identity, request).current());
        assertEquals(403, forbidden.status());
        assertEquals("ADMIN_FORBIDDEN", forbidden.code());
    }

    @Test void failsClosedWhenIdentityIsUnavailable() {
        prepareRequest();
        FeignException failure = mock(FeignException.class);
        when(failure.status()).thenReturn(503);
        when(identity.adminSession("Bearer admin-token", "TRADE_READ",
                "request-trade-admin", TRACE)).thenThrow(failure);

        BusinessException unavailable = assertThrows(BusinessException.class,
                () -> new TradeAdminAuthorityService(identity, request).current());
        assertEquals(503, unavailable.status());
        assertEquals("ADMIN_AUTH_SERVICE_UNAVAILABLE", unavailable.code());
    }

    private void prepareRequest() {
        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-trade-admin");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
    }
}
