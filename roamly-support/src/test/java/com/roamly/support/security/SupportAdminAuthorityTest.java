package com.roamly.support.security;

import com.roamly.support.exception.SupportBusinessException;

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

/** 固定客服管理员实时授权、权限与依赖失败关闭语义。 */
class SupportAdminAuthorityTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";
    private final IdentityClient identity = mock(IdentityClient.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    @Test
    void requiresCustomerServiceReadAndForwardsTrustedContext() {
        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("support-admin-read");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        AdminAuthority expected = new AdminAuthority(
                "9", "CUSTOMER_SERVICE", List.of("CUSTOMER_SERVICE_READ"));
        when(identity.adminSession("Bearer admin-token", "CUSTOMER_SERVICE_READ",
                "support-admin-read", TRACE)).thenReturn(expected);

        assertEquals(expected, new SupportAdminAuthority(identity, request).requireRead());
        verify(identity).adminSession("Bearer admin-token", "CUSTOMER_SERVICE_READ",
                "support-admin-read", TRACE);
    }

    @Test
    void requiresManagePermissionIndependentlyFromReadPermission() {
        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("support-admin-write");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        AdminAuthority expected = new AdminAuthority(
                "9", "CUSTOMER_SERVICE", List.of("CUSTOMER_SERVICE_MANAGE"));
        when(identity.adminSession("Bearer admin-token", "CUSTOMER_SERVICE_MANAGE",
                "support-admin-write", TRACE)).thenReturn(expected);

        assertEquals(expected, new SupportAdminAuthority(identity, request).requireManage());
        verify(identity).adminSession("Bearer admin-token", "CUSTOMER_SERVICE_MANAGE",
                "support-admin-write", TRACE);
    }

    @Test
    void rejectsMissingBearerAndIncompleteAuthority() {
        when(request.getHeaders("Authorization")).thenReturn(Collections.emptyEnumeration());
        assertEquals("UNAUTHORIZED", assertThrows(SupportBusinessException.class,
                () -> new SupportAdminAuthority(identity, request).requireRead()).code());

        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("support-admin-read");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        when(identity.adminSession("Bearer admin-token", "CUSTOMER_SERVICE_READ",
                "support-admin-read", TRACE)).thenReturn(
                        new AdminAuthority("9", "CUSTOMER_SERVICE", List.of()));

        SupportBusinessException forbidden = assertThrows(SupportBusinessException.class,
                () -> new SupportAdminAuthority(identity, request).requireRead());
        assertEquals(403, forbidden.status());
        assertEquals("ADMIN_FORBIDDEN", forbidden.code());
    }

    @Test
    void preservesReviewedIdentityFailuresAndFailsClosedOtherwise() {
        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("support-admin-read");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        FeignException failure = mock(FeignException.class);
        when(failure.status()).thenReturn(503);
        when(identity.adminSession("Bearer admin-token", "CUSTOMER_SERVICE_READ",
                "support-admin-read", TRACE)).thenThrow(failure);

        SupportBusinessException unavailable = assertThrows(SupportBusinessException.class,
                () -> new SupportAdminAuthority(identity, request).requireRead());
        assertEquals(503, unavailable.status());
        assertEquals("ADMIN_AUTH_SERVICE_UNAVAILABLE", unavailable.code());
    }
}
