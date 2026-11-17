package com.roamly.product.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.exception.BusinessException;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.identity.AdminSummary;
import com.roamly.clients.identity.IdentityClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProductAdminAuthorityServiceTest {
    private static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    private final IdentityClient identity = mock(IdentityClient.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    @Test
    void forwardsBearerAndContextForVoucherReviewPermission() {
        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-product-admin");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        var expected = new AdminAuthority("7", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));
        when(identity.adminSession("Bearer admin-token", "VOUCHER_REVIEW",
                "request-product-admin", TRACE)).thenReturn(expected);

        var result = new ProductAdminAuthorityService(identity, request).current();

        assertEquals(expected, result);
        verify(identity).adminSession("Bearer admin-token", "VOUCHER_REVIEW",
                "request-product-admin", TRACE);
    }

    @Test
    void rejectsMissingBearerAndFailsClosedWhenIdentityIsUnavailable() {
        when(request.getHeaders("Authorization")).thenReturn(Collections.emptyEnumeration());
        assertEquals("UNAUTHORIZED", assertThrows(BusinessException.class,
                () -> new ProductAdminAuthorityService(identity, request).current()).code());

        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-product-admin");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        FeignException failure = mock(FeignException.class);
        when(failure.status()).thenReturn(503);
        when(identity.adminSession("Bearer admin-token", "VOUCHER_REVIEW",
                "request-product-admin", TRACE)).thenThrow(failure);

        BusinessException unavailable = assertThrows(BusinessException.class,
                () -> new ProductAdminAuthorityService(identity, request).current());
        assertEquals(503, unavailable.status());
        assertEquals("ADMIN_AUTH_SERVICE_UNAVAILABLE", unavailable.code());
    }

    @Test
    void rejectsAuthoritySnapshotWithoutVoucherReviewPermission() {
        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer admin-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-product-admin");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        when(identity.adminSession("Bearer admin-token", "VOUCHER_REVIEW",
                "request-product-admin", TRACE))
                .thenReturn(new AdminAuthority("7", "PLATFORM_ADMIN", List.of("AUDIT_READ")));

        BusinessException forbidden = assertThrows(BusinessException.class,
                () -> new ProductAdminAuthorityService(identity, request).current());

        assertEquals(403, forbidden.status());
        assertEquals("ADMIN_FORBIDDEN", forbidden.code());
    }

    @Test
    void resolvesHistoricalReviewerSummaryAndFailsClosedOnDependencyFailure() {
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-product-admin");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        when(identity.adminSummary("9", "request-product-admin", TRACE))
                .thenReturn(new AdminSummary("9", "历史审核员", "PLATFORM_ADMIN", "DISABLED"));
        ProductAdminAuthorityService service = new ProductAdminAuthorityService(identity, request);

        assertEquals("历史审核员", service.reviewerDisplayName(9L));

        FeignException failure = mock(FeignException.class);
        when(failure.status()).thenReturn(503);
        when(identity.adminSummary("10", "request-product-admin", TRACE)).thenThrow(failure);
        BusinessException unavailable = assertThrows(
                BusinessException.class, () -> service.reviewerDisplayName(10L));
        assertEquals("ADMIN_SUMMARY_SERVICE_UNAVAILABLE", unavailable.code());
    }
}
