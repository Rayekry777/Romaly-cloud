package com.roamly.finance.security;

import com.roamly.finance.exception.FinanceBusinessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.identity.AdminAuthority;
import com.roamly.clients.identity.IdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 固定finance管理员Bearer传播、按入口选择权限和identity失败关闭语义。 */
class FinanceAdminAuthorityServiceTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";
    private final IdentityClient identity = mock(IdentityClient.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    @Test
    void requiresRefundManageAndForwardsTrustedContext() {
        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-finance-admin");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        var expected = new AdminAuthority("9", "PLATFORM_ADMIN", List.of("REFUND_MANAGE"));
        when(identity.adminSession("Bearer admin-token", "REFUND_MANAGE",
                "request-finance-admin", TRACE)).thenReturn(expected);

        var result = new FinanceAdminAuthorityService(identity, request).current();

        assertEquals(expected, result);
        verify(identity).adminSession("Bearer admin-token", "REFUND_MANAGE",
                "request-finance-admin", TRACE);
    }

    @Test
    void requestsCommissionPermissionForLedgerAndRuleManagement() {
        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-finance-admin");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        var expected = new AdminAuthority("9", "FINANCE", List.of("COMMISSION_MANAGE"));
        when(identity.adminSession("Bearer admin-token", "COMMISSION_MANAGE",
                "request-finance-admin", TRACE)).thenReturn(expected);

        var result = new FinanceAdminAuthorityService(identity, request)
                .current("COMMISSION_MANAGE");

        assertEquals(expected, result);
        verify(identity).adminSession("Bearer admin-token", "COMMISSION_MANAGE",
                "request-finance-admin", TRACE);
    }

    @Test
    void rejectsMissingBearerAndAuthorityWithoutRefundPermission() {
        when(request.getHeaders("Authorization")).thenReturn(Collections.emptyEnumeration());
        assertEquals("UNAUTHORIZED", assertThrows(FinanceBusinessException.class,
                () -> new FinanceAdminAuthorityService(identity, request).current()).code());

        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-finance-admin");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        when(identity.adminSession("Bearer admin-token", "REFUND_MANAGE",
                "request-finance-admin", TRACE)).thenReturn(
                        new AdminAuthority("9", "PLATFORM_ADMIN", List.of("TRADE_READ")));

        FinanceBusinessException forbidden = assertThrows(FinanceBusinessException.class,
                () -> new FinanceAdminAuthorityService(identity, request).current());
        assertEquals(403, forbidden.status());
        assertEquals("ADMIN_FORBIDDEN", forbidden.code());
    }

    @Test
    void failsClosedWhenIdentityIsUnavailable() {
        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-finance-admin");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        FeignException failure = mock(FeignException.class);
        when(failure.status()).thenReturn(503);
        when(identity.adminSession("Bearer admin-token", "REFUND_MANAGE",
                "request-finance-admin", TRACE)).thenThrow(failure);

        FinanceBusinessException unavailable = assertThrows(FinanceBusinessException.class,
                () -> new FinanceAdminAuthorityService(identity, request).current());

        assertEquals(503, unavailable.status());
        assertEquals("ADMIN_AUTH_SERVICE_UNAVAILABLE", unavailable.code());
    }
}
