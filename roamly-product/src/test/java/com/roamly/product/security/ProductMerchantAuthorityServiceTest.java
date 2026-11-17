package com.roamly.product.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.exception.BusinessException;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.clients.merchant.MerchantClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProductMerchantAuthorityServiceTest {
    private static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    private final MerchantClient merchant = mock(MerchantClient.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    @Test
    void forwardsBearerAndGatewayContextToAuthoritativeMerchantSession() {
        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer merchant-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-merchant-product");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        var expected = new MerchantAuthority("7", "TENANT", "ACTIVE", "10",
                List.of("merchant:voucher:manage"));
        when(merchant.session("Bearer merchant-token", "request-merchant-product", TRACE)).thenReturn(expected);

        var result = new ProductMerchantAuthorityService(merchant, request).current();

        assertEquals(expected, result);
        verify(merchant).session("Bearer merchant-token", "request-merchant-product", TRACE);
    }

    @Test
    void rejectsMissingBearerAndFailsClosedWhenMerchantIsUnavailable() {
        when(request.getHeaders("Authorization")).thenReturn(Collections.emptyEnumeration());
        assertEquals("UNAUTHORIZED", assertThrows(BusinessException.class,
                () -> new ProductMerchantAuthorityService(merchant, request).current()).code());

        when(request.getHeaders("Authorization"))
                .thenReturn(Collections.enumeration(List.of("Bearer merchant-token")));
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-merchant-product");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        FeignException failure = mock(FeignException.class);
        when(failure.status()).thenReturn(503);
        when(merchant.session("Bearer merchant-token", "request-merchant-product", TRACE)).thenThrow(failure);

        BusinessException unavailable = assertThrows(BusinessException.class,
                () -> new ProductMerchantAuthorityService(merchant, request).current());
        assertEquals(503, unavailable.status());
        assertEquals("MERCHANT_AUTH_SERVICE_UNAVAILABLE", unavailable.code());
    }
}
