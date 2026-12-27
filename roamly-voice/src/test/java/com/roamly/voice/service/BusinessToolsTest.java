package com.roamly.voice.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.voice.client.Catalog;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

class BusinessToolsTest {
    @Test
    void forwardsRequestContextForProductDetailAndList() {
        var request = mock(HttpServletRequest.class);
        var trace = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("xa-57");
        when(request.getHeader("traceparent")).thenReturn(trace);
        var products = mock(Catalog.Products.class);
        var example = new Catalog.Product("57190", "5739", "双人套餐", 9600L, "30天", "到店使用");
        when(products.get("57190", "xa-57", trace))
                .thenReturn(new Catalog.Data<>(new Catalog.Detail(example)));
        when(products.list("5739", "xa-57", trace)).thenReturn(new Catalog.Data<>(List.of(example)));
        var tools = new BusinessTools(mock(ConsumerIdentityClient.class), null, request, null, products, null, null);
        assertEquals(tools.products(null, "57190"), tools.products("5739", null));
        verify(request, never()).getHeader("Authorization");
    }
}