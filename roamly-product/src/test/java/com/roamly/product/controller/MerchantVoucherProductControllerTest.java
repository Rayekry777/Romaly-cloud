package com.roamly.product.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.product.exception.GlobalExceptionHandler;
import com.roamly.product.result.PageResult;
import com.roamly.product.service.MerchantVoucherProductService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MerchantVoucherProductControllerTest {
    private final MerchantVoucherProductService service = mock(MerchantVoucherProductService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new MerchantVoucherProductController(service))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void delegatesFiltersAndStringProductId() throws Exception {
        org.mockito.Mockito.when(service.list("DRAFT", "CASH", "券", 2, 10))
                .thenReturn(new PageResult<>(List.of(), 2, 10, 0));
        mvc.perform(get("/v1/merchant/voucher-products")
                        .param("reviewStatus", "DRAFT").param("productType", "CASH")
                        .param("keyword", "券").param("page", "2").param("size", "10"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("OK"));
        verify(service).list("DRAFT", "CASH", "券", 2, 10);

        mvc.perform(get("/v1/merchant/voucher-products/9007199254740993"))
                .andExpect(status().isOk());
        verify(service).get(9007199254740993L);
    }

    @Test
    void rejectsInvalidIdentifierBeforeServiceCall() throws Exception {
        mvc.perform(get("/v1/merchant/voucher-products/not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test
    void createsDraftWithOriginalStatusAndValidatesVoucherType() throws Exception {
        mvc.perform(post("/v1/merchant/voucher-products")
                        .contentType("application/json").content("{\"productType\":\"CASH\"}"))
                .andExpect(status().isCreated());
        verify(service).create(new com.roamly.product.dto.MerchantVoucherProductCreateDTO(
                com.roamly.product.enums.VoucherProductType.CASH));

        mvc.perform(post("/v1/merchant/voucher-products")
                        .contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/v1/merchant/voucher-products")
                        .contentType("application/json").content("{\"productType\":\"UNKNOWN\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void acceptsCompleteUpdateSnapshotAndRejectsMissingCollections() throws Exception {
        String valid = """
                {"version":0,"title":"测试券","detailMediaIds":[],"priceAmount":1000,
                 "marketAmount":1000,"merchantSubsidyAmount":0,"totalStock":10,"purchaseLimit":1,
                 "usageRules":[],"excludedDates":[],"reservationRequired":false,
                 "stackable":false,"refundAnytime":true,"refundExpired":true,
                 "packageItems":[],"details":[],"tags":[]}
                """;
        mvc.perform(put("/v1/merchant/voucher-products/31")
                        .contentType("application/json").content(valid))
                .andExpect(status().isOk());
        verify(service).update(eq(31L), any());

        mvc.perform(put("/v1/merchant/voucher-products/31")
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void delegatesDraftDeletionAndRejectsInvalidIdentifier() throws Exception {
        mvc.perform(delete("/v1/merchant/voucher-products/31"))
                .andExpect(status().isNoContent());
        verify(service).delete(31L);

        mvc.perform(delete("/v1/merchant/voucher-products/not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test
    void delegatesCopyAndKeepsCreatedStatus() throws Exception {
        mvc.perform(post("/v1/merchant/voucher-products/31/copies"))
                .andExpect(status().isCreated());
        verify(service).copy(31L);

        mvc.perform(post("/v1/merchant/voucher-products/not-a-number/copies"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ID"));
    }

    @Test
    void validatesAndDelegatesSubmissionIdempotency() throws Exception {
        mvc.perform(post("/v1/merchant/voucher-products/31/submission")
                        .header("Idempotency-Key", "submit-key-31")
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isOk());
        verify(service).submit(eq(31L), eq("submit-key-31"), any());

        mvc.perform(post("/v1/merchant/voucher-products/31/submission")
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void validatesAndDelegatesOffSaleIdempotency() throws Exception {
        mvc.perform(post("/v1/merchant/voucher-products/31/off-sale")
                        .header("Idempotency-Key", "off-sale-key-31")
                        .contentType("application/json")
                        .content("{\"version\":3,\"reason\":\"暂停销售\"}"))
                .andExpect(status().isOk());
        verify(service).offSale(eq(31L), eq("off-sale-key-31"), any());

        mvc.perform(post("/v1/merchant/voucher-products/31/off-sale")
                        .contentType("application/json").content("{\"version\":3}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/v1/merchant/voucher-products/31/off-sale")
                        .header("Idempotency-Key", "off-sale-key-31")
                        .contentType("application/json").content("{\"reason\":\"暂停销售\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/v1/merchant/voucher-products/31/off-sale")
                        .header("Idempotency-Key", "off-sale-key-31")
                        .contentType("application/json")
                        .content("{\"version\":3,\"reason\":\"" + "原".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest());
    }
}
