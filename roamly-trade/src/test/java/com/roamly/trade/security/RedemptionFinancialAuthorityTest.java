package com.roamly.trade.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialContextQuery;
import com.roamly.api.finance.RedemptionFinancialReference;
import com.roamly.clients.finance.FinanceRedemptionReadClient;
import feign.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

/** 不完整或不匹配的资金回执必须失败，不能当成未退款或未结算。 */
class RedemptionFinancialAuthorityTest {
    private final FinanceRedemptionReadClient client = mock(FinanceRedemptionReadClient.class);
    private final List<RedemptionFinancialReference> refs = List.of(new RedemptionFinancialReference("9","8"));
    private RedemptionFinancialAuthority authority() {
        var request = new MockHttpServletRequest(); request.addHeader("X-Roamly-Request-Id","financial-detail-test");
        request.addHeader("traceparent","00-12345678901234567890123456789012-1234567890123456-01");
        request.addHeader("Authorization","Bearer external-user-must-not-propagate");
        return new RedemptionFinancialAuthority(client,request);
    }

    @Test void forwardsOnlyReadContextAndMapsAllExactRequestedIdentitiesWithoutLossOfPrecision() {
        var inputs = List.of(new RedemptionFinancialReference("9007199254740993","9223372036854775807"),new RedemptionFinancialReference("9","8"));
        var first = new RedemptionFinancialContext("9007199254740993","9223372036854775807","21",true,false,true,false);
        var second = context("9","8",null);
        when(client.query(anyString(),anyString(),any())).thenReturn(List.of(second,first));
        var result = authority().read(inputs);
        assertEquals(first,result.get("9007199254740993")); assertEquals(second,result.get("9")); assertEquals(2,result.size());
        var query = ArgumentCaptor.forClass(RedemptionFinancialContextQuery.class);
        verify(client).query(eq("financial-detail-test"),eq("00-12345678901234567890123456789012-1234567890123456-01"),query.capture());
        assertEquals(inputs,query.getValue().items());
        assertThrows(UnsupportedOperationException.class,() -> result.clear());
    }

    @Test void emptyInputSkipsFinanceAndInvalidOrDuplicateInputNeverMakesRemoteCalls() {
        assertEquals(Map.of(),authority().read(List.of())); verifyNoInteractions(client);
        for (var inputs : List.of(List.of(new RedemptionFinancialReference("0","8")),
                List.of(new RedemptionFinancialReference("9","9223372036854775808")),
                List.of(new RedemptionFinancialReference("9","8"),new RedemptionFinancialReference("9","7")))) {
            unavailable(() -> authority().read(inputs));
        }
        unavailable(() -> authority().read(null));
        verifyNoInteractions(client);
    }

    @Test void missingExtraDuplicateWrongOrInvalidRefundIdentityCannotBecomeDefaultFalse() {
        var variants = new ArrayList<List<RedemptionFinancialContext>>();
        variants.add(null); variants.add(List.of()); variants.add(Arrays.asList((RedemptionFinancialContext)null));
        variants.add(List.of(context("9","8",null),context("9","8",null)));
        variants.add(List.of(context("10","8",null))); variants.add(List.of(context("9","99",null)));
        for (String refundId : List.of("0","abc","9223372036854775808")) variants.add(List.of(context("9","8",refundId)));
        for (var response : variants) {
            doReturn(response).when(client).query(anyString(),anyString(),any());
            unavailable(() -> authority().read(refs));
        }
    }

    @Test void everyFeignFailureAndMalformedDecodedReplyBecomesExplicitUnavailable() {
        for (int status : List.of(400,401,403,404,409,500,503)) {
            var request = Request.create(Request.HttpMethod.POST,"http://finance/internal/test",Map.of(),null,StandardCharsets.UTF_8);
            var failure = FeignException.errorStatus("financial-context",Response.builder().request(request).status(status).headers(Map.of()).build());
            doThrow(failure).when(client).query(anyString(),anyString(),any());
            unavailable(() -> authority().read(refs));
        }
        doThrow(new IllegalArgumentException("malformed reply")).when(client).query(anyString(),anyString(),any());
        unavailable(() -> authority().read(refs));
    }

    private RedemptionFinancialContext context(String id,String voucher,String refund) {
        return new RedemptionFinancialContext(id,voucher,refund,false,false,false,false);
    }
    private void unavailable(org.junit.jupiter.api.function.Executable work) {
        var error = assertThrows(BusinessException.class,work);
        assertEquals(503,error.status()); assertEquals("FINANCE_AUTHORITY_UNAVAILABLE",error.code());
    }
}
