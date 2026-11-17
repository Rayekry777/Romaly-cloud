package com.roamly.discovery.client;

import com.roamly.discovery.exception.DiscoveryBusinessException;

import com.roamly.api.merchant.DiscoveryCityReference;
import com.roamly.api.merchant.DiscoveryLocationReference;
import com.roamly.api.merchant.DiscoveryShopTypeReference;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

class MerchantDiscoveryReferenceGatewayTest {
    private final MerchantDiscoveryReferenceClient client = mock(MerchantDiscoveryReferenceClient.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final MerchantDiscoveryReferenceGateway gateway = new MerchantDiscoveryReferenceGateway(client, request);

    @Test
    void validatesOnlySupportedRootsAndDirectChildren() {
        when(client.shopTypes(anyString(), anyString())).thenReturn(List.of(
                new DiscoveryShopTypeReference("1", "美食", null,
                        List.of(new DiscoveryShopTypeReference("11", "咖啡", "1", List.of()))),
                new DiscoveryShopTypeReference("3", "其他", null, List.of())));
        assertEquals("咖啡", gateway.validateCategory(1L, 11L).requestedTypeName());
        assertEquals("INVALID_CATEGORY",
                assertThrows(DiscoveryBusinessException.class,
                        () -> gateway.validateCategory(3L, null)).code());
        assertEquals("INVALID_CATEGORY",
                assertThrows(DiscoveryBusinessException.class,
                        () -> gateway.validateCategory(1L, 12L)).code());
    }

    @Test
    void cityMissIsNotFoundButMalformedAuthorityResponseFailsClosed() {
        when(client.cities(anyString(), anyString())).thenReturn(
                List.of(new DiscoveryCityReference("330100")));
        assertEquals("CITY_NOT_FOUND", assertThrows(DiscoveryBusinessException.class,
                () -> gateway.requireEnabledCity("310100")).code());
        when(client.cities(anyString(), anyString())).thenReturn(null);
        DiscoveryBusinessException malformed = assertThrows(DiscoveryBusinessException.class,
                () -> gateway.requireEnabledCity("330100"));
        assertEquals(503, malformed.status().value());
        assertEquals("MERCHANT_DISCOVERY_AUTHORITY_UNAVAILABLE", malformed.code());
    }

    @Test
    void locationRequiresResolvedCity() {
        when(client.resolve(org.mockito.ArgumentMatchers.eq(120D), org.mockito.ArgumentMatchers.eq(30D),
                anyString(), anyString())).thenReturn(
                        new DiscoveryLocationReference(null, null));
        assertEquals(503, assertThrows(DiscoveryBusinessException.class,
                () -> gateway.resolve(120D, 30D)).status().value());
    }
}
