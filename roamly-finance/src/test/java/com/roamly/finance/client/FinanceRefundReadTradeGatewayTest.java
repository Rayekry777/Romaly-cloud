package com.roamly.finance.client;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.security.FinanceMerchantAfterSalesAuthority;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.api.trade.MerchantRefundCandidateSnapshot;
import com.roamly.clients.trade.TradeRefundReadClient;
import feign.FeignException;
import feign.Request;
import feign.Response;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FinanceRefundReadTradeGatewayTest {
    private final TradeRefundReadClient client = mock(TradeRefundReadClient.class);
    private final FinanceMerchantAfterSalesAuthority authority = mock(FinanceMerchantAfterSalesAuthority.class);
    private final FinanceRefundReadTradeGateway gateway = new FinanceRefundReadTradeGateway(client, authority);

    @Test
    void rejectsMalformedCandidateInsteadOfUsingUntrustedTradeFacts() {
        when(authority.requestId()).thenReturn("request-1");
        when(authority.traceparent()).thenReturn(
                "00-12345678901234567890123456789012-1234567890123456-01");
        when(client.candidate(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new MerchantRefundCandidateSnapshot("91", "商品", "PAID", 1,
                        100L, "72", List.of(new MerchantRefundCandidateSnapshot.Voucher(
                        "71", 1, "1234", "UNUSED", null, true, true, true))));

        FinanceBusinessException exception = assertThrows(FinanceBusinessException.class,
                () -> gateway.candidate(9, 91, "a".repeat(64)));

        assertEquals(503, exception.status());
        assertEquals("TRADE_AUTHORITY_UNAVAILABLE", exception.code());
    }

    @Test
    void distinguishesNoVoucherMatchFromInvalidNullResponse() {
        when(authority.requestId()).thenReturn("request-2");
        when(authority.traceparent()).thenReturn(
                "00-22345678901234567890123456789012-2234567890123456-01");
        when(client.resolveVoucher(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(null);

        FinanceBusinessException exception = assertThrows(FinanceBusinessException.class,
                () -> gateway.resolveVoucher(9, "b".repeat(64)));

        assertEquals(503, exception.status());
        assertEquals("TRADE_AUTHORITY_UNAVAILABLE", exception.code());
    }

    @Test
    void onlyPreservesTrustedCandidateNotFoundAndFailsClosedForRoute404() {
        when(authority.requestId()).thenReturn("request-3");
        when(authority.traceparent()).thenReturn(
                "00-32345678901234567890123456789012-3234567890123456-01");
        when(client.candidate(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(http404("{\"code\":\"REFUND_CANDIDATE_NOT_FOUND\"}"))
                .thenThrow(http404("{\"code\":\"NOT_FOUND\"}"));

        FinanceBusinessException business = assertThrows(FinanceBusinessException.class,
                () -> gateway.candidate(9, 91, "c".repeat(64)));
        FinanceBusinessException route = assertThrows(FinanceBusinessException.class,
                () -> gateway.candidate(9, 91, "c".repeat(64)));

        assertEquals(404, business.status());
        assertEquals("REFUND_CANDIDATE_NOT_FOUND", business.code());
        assertEquals(503, route.status());
        assertEquals("TRADE_AUTHORITY_UNAVAILABLE", route.code());
    }

    private FeignException http404(String body) {
        Request request = Request.create(Request.HttpMethod.GET,
                "/internal/v1/refunds/merchant-candidates/shops/9/keys/91/hash",
                Map.of(), null, StandardCharsets.UTF_8, null);
        Response response = Response.builder().status(404).reason("Not Found")
                .request(request).headers(Map.of()).body(body, StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("candidate", response);
    }
}
