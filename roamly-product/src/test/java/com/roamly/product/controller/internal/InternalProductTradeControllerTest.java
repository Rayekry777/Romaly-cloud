package com.roamly.product.controller.internal;

import com.roamly.product.event.ProductAuditEventStore;
import com.roamly.product.security.ProductTradeAuthorityService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.roamly.product.exception.GlobalExceptionHandler;
import com.roamly.api.product.ProductPurchaseSnapshot;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.api.product.ProductQuantityReceipt;
import com.roamly.api.product.ProductRedemptionSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

class InternalProductTradeControllerTest {
    private final ProductTradeAuthorityService service = mock(ProductTradeAuthorityService.class);
    private final ProductAuditEventStore events = mock(ProductAuditEventStore.class);
    private final MockMvc mvc = mvc();

    private MockMvc mvc() {
        var validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        return MockMvcBuilders.standaloneSetup(new InternalProductTradeController(service, events))
                .setValidator(validator).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void exposesSnapshotAndAllQuantityCommands() throws Exception {
        when(service.snapshot(31L)).thenReturn(new ProductPurchaseSnapshot("31", "10", "CASH", "套餐", null,
                500L, 20L, 30L, 1, 3, 8, "APPROVED", "ON_SALE",
                null, null, "RELATIVE", null, null, 30, 4));
        when(service.redemptionSnapshot(31L)).thenReturn(new ProductRedemptionSnapshot(
                "31", "10", "套餐", "CASH", "代金券", "面值 10.00 元",
                "购买后 30 天内有效", "不可叠加"));
        when(service.reserve(eq("roamly-trade"), eq("reserve-order-31"), eq(31L), any()))
                .thenReturn(new ProductQuantityReceipt("31", 2, 6, 2, "ON_SALE", 5));

        mvc.perform(get("/internal/v1/products/31/purchase-snapshot"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.productId").value("31"));
        mvc.perform(get("/internal/v1/products/31/redemption-snapshot"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.productTypeLabel").value("代金券"));
        mvc.perform(post("/internal/v1/products/31/stock-reservations")
                        .requestAttr("roamly.service.caller", "roamly-trade")
                        .header("Idempotency-Key", "reserve-order-31")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":2}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.availableStock").value(6));
        verify(service).reserve("roamly-trade", "reserve-order-31", 31L, new ProductQuantityCommand(2));

        mvc.perform(post("/internal/v1/products/outbox/global-commits")
                        .requestAttr("roamly.service.caller", "roamly-trade")
                        .header("Idempotency-Key", "product-global-commit-31")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"xid\":\"seata-xid-31\"}"))
                .andExpect(status().isOk());
        verify(events).markGlobalCommitted("seata-xid-31");
    }

    @Test
    void rejectsInvalidProductIdAndQuantityBeforeServiceWrite() throws Exception {
        mvc.perform(get("/internal/v1/products/not-a-number/purchase-snapshot"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER"));
        mvc.perform(post("/internal/v1/products/31/stock-restorations")
                        .requestAttr("roamly.service.caller", "roamly-trade")
                        .header("Idempotency-Key", "restore-order-31")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":0}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
