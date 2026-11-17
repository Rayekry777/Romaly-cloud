package com.roamly.product.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.exception.BusinessException;
import com.roamly.api.merchant.ShopProductSnapshot;
import com.roamly.api.merchant.ShopProductReviewSnapshot;
import com.roamly.clients.merchant.ShopProductClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProductShopGatewayTest {
    private final ShopProductClient client = mock(ShopProductClient.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    @Test
    void forwardsOnlyGeneratedTraceContext() {
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-1");
        when(request.getHeader("traceparent"))
                .thenReturn("00-12345678901234567890123456789012-1234567890123456-01");
        var expected = new ShopProductSnapshot("9", "门店", "3", null, null, 49, "ACTIVE");
        when(client.snapshot("9", "request-1",
                "00-12345678901234567890123456789012-1234567890123456-01")).thenReturn(expected);

        var actual = new ProductShopGateway(client, request).snapshot(9L);

        assertEquals(expected, actual);
        verify(client).snapshot("9", "request-1",
                "00-12345678901234567890123456789012-1234567890123456-01");
    }

    @Test
    void failsWhenGatewayContextIsMissing() {
        BusinessException failure = assertThrows(BusinessException.class,
                () -> new ProductShopGateway(client, request).snapshot(9L));
        assertEquals(500, failure.status());
        assertEquals("INVALID_REQUEST_CONTEXT", failure.code());
    }

    @Test
    void mapsMissingAndUnavailableMerchantDifferently() {
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-1");
        when(request.getHeader("traceparent")).thenReturn("trace-1");
        FeignException missingFeign = mock(FeignException.class);
        FeignException unavailableFeign = mock(FeignException.class);
        when(missingFeign.status()).thenReturn(404);
        when(unavailableFeign.status()).thenReturn(503);
        when(client.snapshot("9", "request-1", "trace-1")).thenThrow(missingFeign);
        when(client.snapshot("10", "request-1", "trace-1")).thenThrow(unavailableFeign);

        BusinessException missing = assertThrows(BusinessException.class,
                () -> new ProductShopGateway(client, request).snapshot(9L));
        BusinessException unavailable = assertThrows(BusinessException.class,
                () -> new ProductShopGateway(client, request).snapshot(10L));

        assertEquals("SHOP_NOT_FOUND", missing.code());
        assertEquals(404, missing.status());
        assertEquals("SHOP_SERVICE_UNAVAILABLE", unavailable.code());
        assertEquals(503, unavailable.status());
    }

    @Test
    void batchesReviewSnapshotsWithTheSameSignedContext() {
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-1");
        when(request.getHeader("traceparent")).thenReturn("trace-1");
        var expected = List.of(new ShopProductReviewSnapshot(
                "9", "门店", "3", null, null, 49, "ACTIVE", "7", "商户"));
        when(client.reviewSnapshots("9,10", "request-1", "trace-1")).thenReturn(expected);

        var actual = new ProductShopGateway(client, request).reviewSnapshots(List.of(9L, 10L, 9L));

        assertEquals(expected, actual);
        verify(client).reviewSnapshots("9,10", "request-1", "trace-1");
    }
}
