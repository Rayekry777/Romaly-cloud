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

/** 只接受订单专用权威回执，内部鉴权故障不得伪装成业务拒绝。 */
class MerchantOrderAuthorityTest {
    private final MerchantClient merchant = mock(MerchantClient.class);
    private TradeAuthorityGateway gateway(boolean bearer) {
        var request = new MockHttpServletRequest();
        if (bearer) request.addHeader("Authorization","Bearer test-order-reader");
        return new TradeAuthorityGateway(mock(ConsumerIdentityClient.class),mock(ProductTradeClient.class),
                mock(ShopTradeClient.class),mock(FinancePaymentClient.class),mock(FinanceRedemptionClient.class),merchant,request);
    }

    @Test void acceptsCurrentOrderScopeAndRejectsIncompleteReplies() {
        var valid = new MerchantAuthority("7","TENANT","ACTIVE","3",List.of("merchant:order:read"),"商户","店",null,"ACTIVE");
        when(merchant.orderReader(anyString(),anyString(),anyString())).thenReturn(valid);
        var current = gateway(true);
        assertEquals(valid,current.requireMerchantOrderReader());
        assertEquals(valid,current.requireMerchantOrderReader());
        verify(merchant).orderReader(anyString(),anyString(),anyString());
        for (var value : new MerchantAuthority[]{null,
                new MerchantAuthority("7","TENANT","ACTIVE","3",List.of()),
                new MerchantAuthority("0","TENANT","ACTIVE","3",List.of("merchant:order:read")),
                new MerchantAuthority("7","TENANT","ACTIVE","9223372036854775808",List.of("merchant:order:read"))}) {
            doReturn(value).when(merchant).orderReader(anyString(),anyString(),anyString());
            assertEquals(503,assertThrows(BusinessException.class, () -> gateway(true).requireMerchantOrderReader()).status());
        }
        verify(merchant,never()).session(anyString(),anyString(),anyString());
    }

    @Test void propagatesOnlyReviewedStatusCodePairsAndRetainsSuspensionMessage() {
        for (var item : List.of(new String[]{"401","UNAUTHORIZED"},new String[]{"403","MERCHANT_ACCOUNT_DISABLED"},
                new String[]{"403","MERCHANT_SHOP_SUSPENDED"},new String[]{"403","MERCHANT_FORBIDDEN"},
                new String[]{"403","MERCHANT_ACTIVATION_REQUIRED"},new String[]{"409","MERCHANT_SHOP_NOT_FOUND"},
                new String[]{"401","INVALID_SERVICE_IDENTITY"},new String[]{"403","SERVICE_SCOPE_DENIED"},
                new String[]{"404","RESOURCE_NOT_FOUND"},new String[]{"503","SERVICE_IDENTITY_UNAVAILABLE"},
                new String[]{"401","MERCHANT_FORBIDDEN"})) {
            int status = Integer.parseInt(item[0]);
            var request = Request.create(Request.HttpMethod.GET,"http://merchant/internal/test",Map.of(),null,StandardCharsets.UTF_8);
            var failure = FeignException.errorStatus("order-reader",Response.builder().request(request).status(status)
                    .headers(Map.of()).body("{\"code\":\"" + item[1] + "\",\"message\":\"所属门店已停用\"}",StandardCharsets.UTF_8).build());
            doThrow(failure).when(merchant).orderReader(anyString(),anyString(),anyString());
            var error = assertThrows(BusinessException.class, () -> gateway(true).requireMerchantOrderReader());
            boolean reviewed = item[1].equals("UNAUTHORIZED") || item[1].startsWith("MERCHANT_") && status != 401;
            assertEquals(reviewed ? status : 503,error.status());
            if (reviewed) assertEquals(item[1],error.code());
            if (item[1].equals("MERCHANT_SHOP_SUSPENDED")) assertEquals("所属门店已停用",error.getMessage());
        }
    }

    @Test void rejectsMissingBearerBeforeCallingMerchant() {
        assertEquals(401,assertThrows(BusinessException.class, () -> gateway(false).requireMerchantOrderReader()).status());
        verifyNoInteractions(merchant);
    }
}
