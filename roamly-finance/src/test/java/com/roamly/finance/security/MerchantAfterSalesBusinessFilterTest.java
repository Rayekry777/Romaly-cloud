package com.roamly.finance.security;

import com.roamly.finance.exception.FinanceBusinessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.clients.merchant.MerchantAfterSalesClient;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class MerchantAfterSalesBusinessFilterTest {
    private final FinanceMerchantAfterSalesAuthority authority =
            mock(FinanceMerchantAfterSalesAuthority.class);
    private final MerchantAfterSalesBusinessFilter filter = new MerchantAfterSalesBusinessFilter(
            authority, JsonMapper.builder().build());

    @Test
    void appliesOperatingGateBeforeMvcCanRejectInvalidPathIdentifier() throws Exception {
        var request = new MockHttpServletRequest("GET", "/v1/merchant/after-sales/not-a-number");
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        verify(authority).businessAccess(request);
        assertTrue(chain.getRequest() != null);
    }

    @Test
    void returnsOperatingFailureWithoutEnteringMvc() throws Exception {
        var request = new MockHttpServletRequest("GET", "/v1/merchant/after-sales/candidate");
        when(authority.businessAccess(request)).thenThrow(new FinanceBusinessException(
                403, "MERCHANT_SHOP_SUSPENDED", "所属门店当前不可经营"));
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(403, response.getStatus());
        assertTrue(response.getContentAsString().contains("MERCHANT_SHOP_SUSPENDED"));
        assertEquals(null, chain.getRequest());
    }

    @Test
    void ignoresUnrelatedWriteAndAdjacentPublicPaths() throws Exception {
        var post = new MockHttpServletRequest("POST", "/v1/merchant/after-sales/91");
        filter.doFilter(post, new MockHttpServletResponse(), new MockFilterChain());
        var adjacent = new MockHttpServletRequest("GET", "/v1/merchant/after-sales-extra");
        filter.doFilter(adjacent, new MockHttpServletResponse(), new MockFilterChain());

        verify(authority, never()).businessAccess(org.mockito.ArgumentMatchers.any());
    }

    @Test void appliesOperatingGateToCreate() throws Exception {
        var post = new MockHttpServletRequest("POST", "/v1/merchant/after-sales");
        filter.doFilter(post, new MockHttpServletResponse(), new MockFilterChain());
        verify(authority).businessAccess(post);
    }

    @Test
    void earlyFilterAccessUsesRawRequestWithoutRequestContextProxy() {
        MerchantAfterSalesClient client = mock(MerchantAfterSalesClient.class);
        HttpServletRequest requestProxy = mock(HttpServletRequest.class);
        when(requestProxy.getAttribute(org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new IllegalStateException("No thread-bound request found"));
        var rawRequest = new MockHttpServletRequest("GET", "/v1/merchant/after-sales");
        rawRequest.addHeader("Authorization", "Bearer merchant-token");
        MerchantAuthority expected = new MerchantAuthority(
                "1", "TENANT", "ACTIVE", "2", List.of("AFTER_SALES_READ"));
        when(client.access(org.mockito.ArgumentMatchers.eq("Bearer merchant-token"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(expected);
        var realAuthority = new FinanceMerchantAfterSalesAuthority(client, requestProxy);

        MerchantAuthority result = realAuthority.businessAccess(rawRequest);

        assertEquals(expected, result);
        verify(client).access(org.mockito.ArgumentMatchers.eq("Bearer merchant-token"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }
}
