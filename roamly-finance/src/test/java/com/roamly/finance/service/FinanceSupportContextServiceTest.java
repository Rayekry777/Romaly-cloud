package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceSupportContextRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.roamly.api.support.SupportRefundContextQuery;
import com.roamly.api.support.MerchantSupportRefundContextQuery;
import org.junit.jupiter.api.Test;

class FinanceSupportContextServiceTest {
    @Test
    void returnsOnlyRefundOrderLink() {
        FinanceSupportContextRepository repository = mock(FinanceSupportContextRepository.class);
        when(repository.findRefundOrder(7, 101)).thenReturn(71L);
        var result = new FinanceSupportContextService(repository).resolve(
                "roamly-support", new SupportRefundContextQuery("7", "101"));
        assertEquals("71", result.refundOrderId());
    }

    @Test
    void hidesMissingOrForeignRefund() {
        FinanceSupportContextRepository repository = mock(FinanceSupportContextRepository.class);
        when(repository.findRefundOrder(7, 101)).thenReturn(null);
        var service = new FinanceSupportContextService(repository);
        FinanceBusinessException error = assertThrows(FinanceBusinessException.class,
                () -> service.resolve("roamly-support",
                        new SupportRefundContextQuery("7", "101")));
        assertEquals(404, error.status());
        assertEquals("RELATED_RESOURCE_NOT_FOUND", error.code());
    }

    @Test
    void returnsMerchantRefundOrderLinkOwnedByShop() {
        FinanceSupportContextRepository repository = mock(FinanceSupportContextRepository.class);
        when(repository.findMerchantRefundOrder(27, 101)).thenReturn(71L);
        var result = new FinanceSupportContextService(repository).resolveMerchant(
                "roamly-support", new MerchantSupportRefundContextQuery("27", "101"));
        assertEquals("71", result.refundOrderId());
    }

    @Test
    void rejectsCallerOutsideDedicatedScope() {
        var service = new FinanceSupportContextService(mock(FinanceSupportContextRepository.class));
        FinanceBusinessException error = assertThrows(FinanceBusinessException.class,
                () -> service.resolve("roamly-trade",
                        new SupportRefundContextQuery("7", "101")));
        assertEquals(403, error.status());
    }
}
