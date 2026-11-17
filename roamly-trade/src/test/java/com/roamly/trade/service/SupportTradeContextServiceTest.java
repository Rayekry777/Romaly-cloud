package com.roamly.trade.service;

import com.roamly.trade.repository.SupportTradeContextRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.support.SupportTradeContextQuery;
import com.roamly.api.support.MerchantSupportTradeContextQuery;
import org.junit.jupiter.api.Test;

class SupportTradeContextServiceTest {
    @Test
    void returnsOnlyAuthoritativeOrderLinks() {
        SupportTradeContextRepository repository = mock(SupportTradeContextRepository.class);
        when(repository.findOrder(7, 71)).thenReturn(71L);
        when(repository.findVoucherOrder(7, 81)).thenReturn(71L);
        when(repository.findRedemptionOrder(7, 91)).thenReturn(71L);
        var service = new SupportTradeContextService(repository);

        var result = service.resolve("roamly-support",
                new SupportTradeContextQuery("7", "71", "81", "91"));

        assertEquals("71", result.orderOrderId());
        assertEquals("71", result.voucherOrderId());
        assertEquals("71", result.redemptionOrderId());
    }

    @Test
    void hidesMissingOrForeignResource() {
        SupportTradeContextRepository repository = mock(SupportTradeContextRepository.class);
        when(repository.findOrder(7, 71)).thenReturn(71L);
        when(repository.findVoucherOrder(7, 81)).thenReturn(null);
        var service = new SupportTradeContextService(repository);

        BusinessException error = assertThrows(BusinessException.class, () -> service.resolve(
                "roamly-support", new SupportTradeContextQuery("7", "71", "81", null)));

        assertEquals(404, error.status());
        assertEquals("RELATED_RESOURCE_NOT_FOUND", error.code());
    }

    @Test
    void returnsOnlyMerchantShopOrderLinks() {
        SupportTradeContextRepository repository = mock(SupportTradeContextRepository.class);
        when(repository.findMerchantOrder(27, 71)).thenReturn(71L);
        when(repository.findMerchantVoucherOrder(27, 81)).thenReturn(71L);
        when(repository.findMerchantRedemptionOrder(27, 91)).thenReturn(71L);
        var service = new SupportTradeContextService(repository);

        var result = service.resolveMerchant("roamly-support",
                new MerchantSupportTradeContextQuery("27", "71", "81", "91"));

        assertEquals("71", result.orderOrderId());
        assertEquals("71", result.voucherOrderId());
        assertEquals("71", result.redemptionOrderId());
    }

    @Test
    void rejectsCallerOutsideDedicatedScope() {
        var service = new SupportTradeContextService(mock(SupportTradeContextRepository.class));
        BusinessException error = assertThrows(BusinessException.class, () -> service.resolve(
                "roamly-finance", new SupportTradeContextQuery("7", null, null, null)));
        assertEquals(403, error.status());
    }
}
