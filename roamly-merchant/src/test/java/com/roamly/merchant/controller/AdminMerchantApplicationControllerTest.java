package com.roamly.merchant.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.merchant.service.AdminMerchantApplicationQueryService;
import com.roamly.merchant.service.AdminMerchantApplicationReviewService;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.merchant.security.AdminAuthorityService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AdminMerchantApplicationControllerTest {
    @Test void returnsPrivateImageHeadersAndBytes() throws Exception {
        AdminMerchantApplicationQueryService service=mock(AdminMerchantApplicationQueryService.class);
        AdminMerchantApplicationReviewService reviews=mock(AdminMerchantApplicationReviewService.class);
        HttpServletRequest request=mock(HttpServletRequest.class);
        AdminAuthority authority=new AdminAuthority("7","MERCHANT_REVIEWER",
            List.of("MERCHANT_APPLICATION_REVIEW"));
        when(request.getAttribute(AdminAuthorityService.ATTRIBUTE)).thenReturn(authority);
        when(service.readMedia(authority,"20","9")).thenReturn(
            new AdminMerchantApplicationQueryService.AdminMediaContent(
                new byte[] {1,2,3},"image/png","营业执照.png"));
        MockMvc mvc=MockMvcBuilders.standaloneSetup(
            new AdminMerchantApplicationController(service,reviews,request)).build();

        mvc.perform(get("/v1/admin/merchant-applications/20/media/9/content"))
            .andExpect(status().isOk())
            .andExpect(content().contentType(MediaType.IMAGE_PNG))
            .andExpect(content().bytes(new byte[] {1,2,3}))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL,"max-age=300, private"));
    }
}
