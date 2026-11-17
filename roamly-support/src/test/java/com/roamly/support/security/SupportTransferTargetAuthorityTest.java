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
import java.util.List;
import org.junit.jupiter.api.Test;

/** 固定目标管理员在事务外实时校验、角色限制与失败关闭语义。 */
class SupportTransferTargetAuthorityTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";
    private final IdentityClient identity = mock(IdentityClient.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final SupportTransferTargetAuthority authority =
            new SupportTransferTargetAuthority(identity, request);

    @Test
    void acceptsActiveCustomerServiceWithoutForwardingExternalBearer() {
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("transfer-target");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        AdminAuthority target = new AdminAuthority(
                "10", "CUSTOMER_SERVICE", List.of("CUSTOMER_SERVICE_READ"));
        when(identity.adminAuthority("10", "transfer-target", TRACE)).thenReturn(target);

        assertEquals(target, authority.requireEligible(10L));
        verify(identity).adminAuthority("10", "transfer-target", TRACE);
    }

    @Test
    void mapsDisabledMissingAndWrongRoleToStableInvalidTarget() {
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("transfer-target");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        when(identity.adminAuthority("10", "transfer-target", TRACE)).thenReturn(
                new AdminAuthority("10", "FINANCE", List.of()));
        assertInvalidTarget(() -> authority.requireEligible(10L));

        FeignException disabled = mock(FeignException.class);
        when(disabled.status()).thenReturn(401);
        when(identity.adminAuthority("11", "transfer-target", TRACE)).thenThrow(disabled);
        assertInvalidTarget(() -> authority.requireEligible(11L));
    }

    @Test
    void failsClosedWhenIdentityCannotVerifyTarget() {
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("transfer-target");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        FeignException failure = mock(FeignException.class);
        when(failure.status()).thenReturn(503);
        when(identity.adminAuthority("10", "transfer-target", TRACE)).thenThrow(failure);

        SupportBusinessException error = assertThrows(
                SupportBusinessException.class, () -> authority.requireEligible(10L));
        assertEquals(503, error.status());
        assertEquals("ADMIN_AUTH_SERVICE_UNAVAILABLE", error.code());
    }

    private void assertInvalidTarget(Runnable action) {
        SupportBusinessException error = assertThrows(
                SupportBusinessException.class, action::run);
        assertEquals(400, error.status());
        assertEquals("INVALID_TRANSFER_TARGET", error.code());
    }
}
