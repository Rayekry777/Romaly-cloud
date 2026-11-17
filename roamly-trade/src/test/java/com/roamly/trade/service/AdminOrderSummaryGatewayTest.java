package com.roamly.trade.service;

import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.finance.FinancePaymentClient;
import com.roamly.clients.finance.FinanceRedemptionClient;
import com.roamly.clients.merchant.MerchantClient;
import com.roamly.clients.product.ProductTradeClient;
import com.roamly.clients.merchant.ShopTradeClient;
import feign.FeignException;
import feign.Request;
import feign.Response;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 只有所有者明确业务404能代表缺失，路由与身份故障不能隐藏。 */
class AdminOrderSummaryGatewayTest {
    @AfterEach void clearXid() {
        if (RootContext.getXID() != null) RootContext.unbind();
    }

    @Test void batchPresentationTemporarilySuspendsAndRestoresGlobalXid() {
        RootContext.bind("192.168.126.129:8091:901");
        var item = new com.roamly.api.product.ProductOrderPresentation(
                "1", "CASH", "代金券", null);
        when(products.orderPresentations(eq("1"), anyString(), anyString())).thenAnswer(invocation -> {
            assertNull(RootContext.getXID());
            return java.util.List.of(item);
        });

        assertEquals(item, gateway.orderPresentations(java.util.List.of(1L)).get(1L));
        assertEquals("192.168.126.129:8091:901", RootContext.getXID());
    }

    @Test void batchPresentationRestoresGlobalXidWhenOwnerCallFails() {
        RootContext.bind("192.168.126.129:8091:902");
        when(products.orderPresentations(eq("1"), anyString(), anyString())).thenAnswer(invocation -> {
            assertNull(RootContext.getXID());
            throw new IllegalStateException("product unavailable");
        });

        assertEquals("PRODUCT_AUTHORITY_UNAVAILABLE", assertThrows(BusinessException.class,
                () -> gateway.orderPresentations(java.util.List.of(1L))).code());
        assertEquals("192.168.126.129:8091:902", RootContext.getXID());
    }

    @Test void stockWriteStillPropagatesGlobalXid() {
        RootContext.bind("192.168.126.129:8091:903");
        var receipt = mock(com.roamly.api.product.ProductQuantityReceipt.class);
        when(products.reserve(eq("31"), eq("order-key-001"),
                eq("192.168.126.129:8091:903"), anyString(), anyString(), any())).thenReturn(receipt);

        assertSame(receipt, gateway.reserveStock(31L, 1, 2, "order-key-001"));
        assertEquals("192.168.126.129:8091:903", RootContext.getXID());
    }

    @Test void batchPresentationRejectsUnexpectedAndDuplicateOwnerIds() {
        var item = new com.roamly.api.product.ProductOrderPresentation("3", "CASH", "代金券", null);
        when(products.orderPresentations(eq("1-2"), anyString(), anyString())).thenReturn(java.util.List.of(item));
        assertEquals("PRODUCT_AUTHORITY_UNAVAILABLE", assertThrows(BusinessException.class,
                () -> gateway.orderPresentations(java.util.List.of(1L, 2L))).code());
        var duplicate = new com.roamly.api.product.ProductOrderPresentation("1", "CASH", "代金券", null);
        when(products.orderPresentations(eq("1-2"), anyString(), anyString())).thenReturn(java.util.List.of(duplicate, duplicate));
        assertEquals(503, assertThrows(BusinessException.class,
                () -> gateway.orderPresentations(java.util.List.of(1L, 2L))).status());
    }

    @Test void emptyBatchSkipsOwnerAndMissingProductsMayReturnEmpty() {
        assertTrue(gateway.orderPresentations(java.util.List.of()).isEmpty());
        verifyNoInteractions(products);
        when(products.orderPresentations(eq("1"), anyString(), anyString())).thenReturn(java.util.List.of());
        assertTrue(gateway.orderPresentations(java.util.List.of(1L)).isEmpty());
    }
    private final ProductTradeClient products = mock(ProductTradeClient.class);
    private final ShopTradeClient shops = mock(ShopTradeClient.class);
    private final TradeAuthorityGateway gateway = new TradeAuthorityGateway(mock(ConsumerIdentityClient.class),
            products, shops, mock(FinancePaymentClient.class), mock(FinanceRedemptionClient.class),
            mock(MerchantClient.class), new MockHttpServletRequest());

    @Test void productBusiness404IsNullButUnknown404AndNullReplyFailClosed() {
        when(products.orderSummary(eq("1"), anyString(), anyString()))
                .thenThrow(error(404, "VOUCHER_PRODUCT_NOT_FOUND"));
        assertNull(gateway.orderProduct(1L));
        when(products.orderSummary(eq("1"), anyString(), anyString()))
                .thenThrow(error(404, "RESOURCE_NOT_FOUND"));
        assertEquals("PRODUCT_AUTHORITY_UNAVAILABLE", assertThrows(BusinessException.class,
                () -> gateway.orderProduct(1L)).code());
        when(products.orderSummary(eq("1"), anyString(), anyString())).thenReturn(null);
        assertEquals(503, assertThrows(BusinessException.class, () -> gateway.orderProduct(1L)).status());
    }

    @Test void shopBusiness404IsNullButUnauthorizedReplyFailsClosed() {
        when(shops.orderSummary(eq("2"), anyString(), anyString())).thenThrow(error(404, "SHOP_NOT_FOUND"));
        assertNull(gateway.orderShop(2L));
        when(shops.orderSummary(eq("2"), anyString(), anyString())).thenThrow(error(401, "INVALID_SERVICE_IDENTITY"));
        assertEquals("MERCHANT_AUTHORITY_UNAVAILABLE", assertThrows(BusinessException.class,
                () -> gateway.orderShop(2L)).code());
    }

    private FeignException error(int status, String code) {
        var request = Request.create(Request.HttpMethod.GET, "http://owner/internal/test", Map.of(),
                null, StandardCharsets.UTF_8, null);
        return FeignException.errorStatus("orderSummary", Response.builder().status(status)
                .reason("test").request(request).body("{\"code\":\"" + code + "\"}", StandardCharsets.UTF_8).build());
    }
}
