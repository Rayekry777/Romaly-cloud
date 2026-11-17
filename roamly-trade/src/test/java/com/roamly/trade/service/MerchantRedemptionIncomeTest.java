package com.roamly.trade.service;

import com.roamly.trade.repository.MerchantRedemptionIncomeRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.RedemptionIncomeBreakdownVO;
import com.roamly.api.merchant.MerchantAuthority;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 核销收入必须来自本店历史快照，核销员不依赖ORDER_READ。 */
class MerchantRedemptionIncomeTest {
    private final TradeAuthorityGateway gateway = mock(TradeAuthorityGateway.class);
    private final MerchantRedemptionIncomeRepository repository = mock(MerchantRedemptionIncomeRepository.class);
    private final MerchantRedemptionIncomeService service = new MerchantRedemptionIncomeService(gateway,repository);

    @Test void authorityFailureSkipsAllTradeReads() {
        doThrow(new BusinessException(503,"MERCHANT_AUTH_SERVICE_UNAVAILABLE","unavailable"))
                .when(gateway).requireMerchantRedemptionReader();
        assertEquals(503,assertThrows(BusinessException.class,() -> service.get(9L)).status());
        verifyNoInteractions(repository);
    }

    @Test void verifierCanReadExactSnapshotWithoutPermissionOrAmountRecalculation() {
        when(gateway.requireMerchantRedemptionReader()).thenReturn(new MerchantAuthority("7","VERIFIER","ACTIVE","3",List.of("merchant:redemption:manage")));
        var snapshot = new RedemptionIncomeBreakdownVO(10000L,100L,200L,9700L,12345L,321,101L,-23L);
        when(repository.find(9L,3L)).thenReturn(snapshot);
        assertSame(snapshot,service.get(9L));
        verify(repository).find(9L,3L); verify(gateway,never()).requireMerchantOrderReader();
    }

    @Test void missingAndForeignResourcesUseSameScoped404() {
        when(gateway.requireMerchantRedemptionReader()).thenReturn(new MerchantAuthority("7","TENANT","ACTIVE","3",List.of()));
        assertEquals("REDEMPTION_NOT_FOUND",assertThrows(BusinessException.class,() -> service.get(9L)).code());
        verify(repository).find(9L,3L); verifyNoMoreInteractions(repository);
    }
}
