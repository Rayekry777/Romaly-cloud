package com.roamly.trade.service;

import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.finance.FinancePaymentClient;
import com.roamly.clients.finance.FinanceRedemptionClient;
import com.roamly.clients.merchant.MerchantClient;
import com.roamly.clients.product.ProductTradeClient;
import com.roamly.clients.merchant.ShopTradeClient;
import feign.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class MerchantRedemptionReaderTest {
    private final MerchantClient merchant = mock(MerchantClient.class);
    private TradeAuthorityGateway gateway() {
        var request = new MockHttpServletRequest(); request.addHeader("Authorization","Bearer test-reader");
        return new TradeAuthorityGateway(mock(ConsumerIdentityClient.class),mock(ProductTradeClient.class),mock(ShopTradeClient.class),
                mock(FinancePaymentClient.class),mock(FinanceRedemptionClient.class),merchant,request);
    }

    @Test void verifierReadDoesNotReuseOrPopulateOrderPermissionCache() {
        var reader = new MerchantAuthority("7","VERIFIER","ACTIVE","3",List.of("merchant:redemption:manage"),"核销员","门店",null,"ACTIVE");
        when(merchant.redemptionReader(anyString(),anyString(),anyString())).thenReturn(reader);
        var current = gateway();
        assertEquals(reader,current.requireMerchantRedemptionReader());
        assertEquals(reader,current.requireMerchantRedemptionReader());
        verify(merchant).redemptionReader(anyString(),anyString(),anyString());
        assertEquals(503,assertThrows(BusinessException.class,current::requireMerchantOrderReader).status());
        verify(merchant).orderReader(anyString(),anyString(),anyString());
    }

    @Test void missingShopStatusInvalidReplyAndInternalDenialFailClosed() {
        when(merchant.redemptionReader(anyString(),anyString(),anyString()))
                .thenReturn(new MerchantAuthority("7","VERIFIER","ACTIVE","3",List.of()));
        assertEquals(503,assertThrows(BusinessException.class,() -> gateway().requireMerchantRedemptionReader()).status());
        var request = Request.create(Request.HttpMethod.GET,"http://merchant/internal/test",Map.of(),null,StandardCharsets.UTF_8);
        var denial = FeignException.errorStatus("reader",Response.builder().request(request).status(403).headers(Map.of())
                .body("{\"code\":\"SERVICE_SCOPE_DENIED\"}",StandardCharsets.UTF_8).build());
        doThrow(denial).when(merchant).redemptionReader(anyString(),anyString(),anyString());
        assertEquals("MERCHANT_AUTH_SERVICE_UNAVAILABLE",assertThrows(BusinessException.class,() -> gateway().requireMerchantRedemptionReader()).code());
    }
}
