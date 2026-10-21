package com.ray.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ray.handler.GlobalExceptionHandler;
import com.ray.service.VoucherProductService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class VoucherProductControllerTest {
    private VoucherProductService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(VoucherProductService.class);
        mvc = MockMvcBuilders.standaloneSetup(new VoucherProductController(service))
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
}
