package com.roamly.merchant.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.api.product.ProductShopApplicability;
import com.roamly.clients.product.ProductShopApplicabilityClient;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class PublicShopProductAuthorityTest {
    @Test void generatesSafeContextAndAcceptsOnlyMatchingCanonicalAssociation() {
        var client = mock(ProductShopApplicabilityClient.class);
        var service = new PublicShopProductAuthority(client, new MockHttpServletRequest());
        when(client.read(eq("31"), anyString(), anyString())).thenReturn(new ProductShopApplicability("31", "9007199254740993"));
        assertEquals(9007199254740993L, service.shopOf(31L));
        when(client.read(eq("31"), anyString(), anyString())).thenReturn(new ProductShopApplicability("31", null));
        assertNull(service.shopOf(31L));
        for (var response : new ProductShopApplicability[] {new ProductShopApplicability("32", "9"),
                new ProductShopApplicability("31", "0"), new ProductShopApplicability("31", "01"),
                new ProductShopApplicability("31", "9223372036854775808")}) {
            when(client.read(eq("31"), anyString(), anyString())).thenReturn(response);
            assertEquals(503, assertThrows(BusinessException.class, () -> service.shopOf(31L)).status());
        }
        when(client.read(eq("31"), anyString(), anyString())).thenThrow(new IllegalStateException("down"));
        assertEquals("PRODUCT_AUTHORITY_UNAVAILABLE", assertThrows(BusinessException.class, () -> service.shopOf(31L)).code());
    }
}
