package com.roamly.support.client;

import com.roamly.support.exception.SupportBusinessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.roamly.api.support.SupportRefundContext;
import com.roamly.api.support.SupportRefundContextQuery;
import com.roamly.api.support.SupportTradeContext;
import com.roamly.api.support.SupportTradeContextQuery;
import com.roamly.api.support.MerchantSupportRefundContextQuery;
import com.roamly.api.support.MerchantSupportTradeContextQuery;
import com.roamly.clients.trade.SupportRefundContextClient;
import com.roamly.clients.trade.SupportTradeContextClient;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SupportRelatedContextGatewayTest {
    private static final String TRACE =
            "00-12345678901234567890123456789012-1234567890123456-01";
    private SupportTradeContextClient trade;
    private SupportRefundContextClient finance;
    private SupportRelatedContextGateway gateway;

    @BeforeEach
    void setUp() {
        trade = mock(SupportTradeContextClient.class);
        finance = mock(SupportRefundContextClient.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("request-support-create");
        when(request.getHeader("traceparent")).thenReturn(TRACE);
        gateway = new SupportRelatedContextGateway(trade, finance, request);
    }

    @Test
    void acceptsResourcesOnOneAuthoritativeOrderChain() {
        var tradeQuery = new SupportTradeContextQuery("7", "71", "81", "91");
        var refundQuery = new SupportRefundContextQuery("7", "101");
        when(trade.resolve(tradeQuery, "request-support-create", TRACE))
                .thenReturn(new SupportTradeContext("71", "71", "71"));
        when(finance.resolve(refundQuery, "request-support-create", TRACE))
                .thenReturn(new SupportRefundContext("71"));

        var result = gateway.resolve(7L, "71", "81", "101", "91");

        assertEquals(71L, result.orderId());
        assertEquals(81L, result.voucherId());
        assertEquals(101L, result.refundId());
        assertEquals(91L, result.redemptionId());
    }

    @Test
    void rejectsResourcesFromDifferentOrderChains() {
        when(trade.resolve(new SupportTradeContextQuery("7", "71", null, null),
                "request-support-create", TRACE))
                .thenReturn(new SupportTradeContext("71", null, null));
        when(finance.resolve(new SupportRefundContextQuery("7", "101"),
                "request-support-create", TRACE))
                .thenReturn(new SupportRefundContext("72"));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> gateway.resolve(7L, "71", null, "101", null));
        assertEquals(400, error.status());
        assertEquals("RELATED_RESOURCE_MISMATCH", error.code());
    }

    @Test
    void acceptsMerchantResourcesOwnedByAuthoritativeShop() {
        var tradeQuery = new MerchantSupportTradeContextQuery("27", "71", "81", "91");
        var refundQuery = new MerchantSupportRefundContextQuery("27", "101");
        when(trade.resolveMerchant(tradeQuery, "request-support-create", TRACE))
                .thenReturn(new SupportTradeContext("71", "71", "71"));
        when(finance.resolveMerchant(refundQuery, "request-support-create", TRACE))
                .thenReturn(new SupportRefundContext("71"));

        var result = gateway.resolveMerchant(27L, "71", "81", "101", "91");

        assertEquals(71L, result.orderId());
        assertEquals(81L, result.voucherId());
        assertEquals(101L, result.refundId());
        assertEquals(91L, result.redemptionId());
    }

    @Test
    void skipsRemoteDependenciesForGeneralTicket() {
        var result = gateway.resolve(7L, null, null, null, null);
        assertNull(result.orderId());
        verifyNoInteractions(trade, finance);
    }
}
