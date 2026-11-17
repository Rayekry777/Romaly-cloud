package com.roamly.product.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.product.exception.GlobalExceptionHandler;
import com.roamly.product.service.VoucherProductService;
import com.roamly.product.client.ProductMediaGateway;
import com.roamly.product.service.VoucherProductMediaService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class VoucherProductControllerTest {
    private VoucherProductService service;
    private VoucherProductMediaService media;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(VoucherProductService.class);
        media = mock(VoucherProductMediaService.class);
        mvc = MockMvcBuilders.standaloneSetup(new VoucherProductController(service, media))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void listDelegatesStringIdAndOptionalStatus() throws Exception {
        mvc.perform(get("/v1/shops/9007199254740993/voucher-products").param("status", "ON_SALE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data").isArray());

        verify(service).listByShop(9007199254740993L, "ON_SALE");
    }

    @Test
    void detailDelegatesStringId() throws Exception {
        mvc.perform(get("/v1/voucher-products/3001"))
                .andExpect(status().isOk());

        verify(service).getDetail(3001L);
    }

    @Test
    void rejectsInvalidIdentifiersBeforeServiceCall() throws Exception {
        mvc.perform(get("/v1/voucher-products/not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test
    void retiredGlobalFeedRemainsUnmapped() throws Exception {
        mvc.perform(get("/v1/voucher-products"))
                .andExpect(status().isNotFound());
    }

    @Test
    void servesApprovedProductMediaWithMonolithHeaders() throws Exception {
        when(media.content(3001L, 7001L)).thenReturn(new ProductMediaGateway.ProductMediaContent(
                new byte[] {1, 2, 3}, "image/png", "券封面.png"));

        mvc.perform(get("/v1/voucher-products/3001/media/7001/content"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .content().contentType("image/png"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .content().bytes(new byte[] {1, 2, 3}))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string("Cache-Control", "max-age=3600, public"));

        verify(media).content(3001L, 7001L);
    }
}
