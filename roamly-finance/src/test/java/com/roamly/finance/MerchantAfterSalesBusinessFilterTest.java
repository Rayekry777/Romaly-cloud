package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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

        verify(authority).businessAccess();
        assertTrue(chain.getRequest() != null);
    }

    @Test
    void returnsOperatingFailureWithoutEnteringMvc() throws Exception {
        when(authority.businessAccess()).thenThrow(new FinanceBusinessException(
                403, "MERCHANT_SHOP_SUSPENDED", "所属门店当前不可经营"));
        var request = new MockHttpServletRequest("GET", "/v1/merchant/after-sales/candidate");
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(403, response.getStatus());
        assertTrue(response.getContentAsString().contains("MERCHANT_SHOP_SUSPENDED"));
        assertEquals(null, chain.getRequest());
    }

    @Test
    void ignoresWriteAndAdjacentPublicPaths() throws Exception {
        var post = new MockHttpServletRequest("POST", "/v1/merchant/after-sales");
        filter.doFilter(post, new MockHttpServletResponse(), new MockFilterChain());
        var adjacent = new MockHttpServletRequest("GET", "/v1/merchant/after-sales-extra");
        filter.doFilter(adjacent, new MockHttpServletResponse(), new MockFilterChain());

        verify(authority, never()).businessAccess();
    }
}
