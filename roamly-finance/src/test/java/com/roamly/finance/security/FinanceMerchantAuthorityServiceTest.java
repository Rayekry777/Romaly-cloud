package com.roamly.finance.security;

import com.roamly.finance.exception.FinanceBusinessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.clients.merchant.MerchantClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 固定商户Bearer传播、激活门禁和merchant依赖失败关闭语义。 */
class FinanceMerchantAuthorityServiceTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";
    private final MerchantClient merchants = mock(MerchantClient.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    @Test
    void returnsActiveMerchantAndForwardsTrustedContext() {
        context();
        MerchantAuthority expected = new MerchantAuthority(
                "9", "TENANT", "ACTIVE", "31", List.of());
        when(merchants.session("Bearer merchant-token", "request-finance-merchant", TRACE))
                .thenReturn(expected);

        MerchantAuthority result = new FinanceMerchantAuthorityService(
                merchants, request).current();

        assertEquals(expected, result);
        verify(merchants).session("Bearer merchant-token", "request-finance-merchant", TRACE);
    }

    @Test
    void rejectsMissingBearerAndInactiveAccount() {
        when(request.getHeaders("Authorization")).thenReturn(Collections.emptyEnumeration());
        assertEquals("UNAUTHORIZED", assertThrows(FinanceBusinessException.class,
                () -> new FinanceMerchantAuthorityService(merchants, request).current()).code());

        context();
        when(merchants.session("Bearer merchant-token", "request-finance-merchant", TRACE))
                .thenReturn(new MerchantAuthority(
                        "9", "TENANT", "PENDING", null, List.of()));
        FinanceBusinessException inactive = assertThrows(FinanceBusinessException.class,
                () -> new FinanceMerchantAuthorityService(merchants, request).current());
        assertEquals(403, inactive.status());
        assertEquals("MERCHANT_ACTIVATION_REQUIRED", inactive.code());
    }

    @Test
    void failsClosedWhenMerchantIsUnavailableOrReturnsMalformedIds() {
        context();
        FeignException failure = mock(FeignException.class);
        when(failure.status()).thenReturn(503);
        when(merchants.session("Bearer merchant-token", "request-finance-merchant", TRACE))
                .thenThrow(failure);
        FinanceBusinessException unavailable = assertThrows(FinanceBusinessException.class,
                () -> new FinanceMerchantAuthorityService(merchants, request).current());
        assertEquals("MERCHANT_AUTH_SERVICE_UNAVAILABLE", unavailable.code());

        reset(merchants);
        when(merchants.session("Bearer merchant-token", "request-finance-merchant", TRACE))
                .thenReturn(new MerchantAuthority(
                        "invalid", "TENANT", "ACTIVE", "31", List.of()));
        FinanceBusinessException malformed = assertThrows(FinanceBusinessException.class,
                () -> new FinanceMerchantAuthorityService(merchants, request).current());
        assertEquals("MERCHANT_AUTH_SERVICE_UNAVAILABLE", malformed.code());
    }

    private void context() {
        when(request.getHeaders("Authorization"))
                .thenAnswer(ignored -> Collections.enumeration(
                        List.of("Bearer merchant-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-finance-merchant");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
    }
}
