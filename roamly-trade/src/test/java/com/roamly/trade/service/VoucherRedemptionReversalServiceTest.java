package com.roamly.trade.service;

import com.roamly.trade.event.TradeRedemptionEventStore;
import com.roamly.trade.repository.TradeRedemptionRepository;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.VoucherRedemptionReversalTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.dto.VoucherRedemptionReversalDTO;
import com.roamly.trade.exception.BusinessException;
import com.roamly.api.merchant.MerchantAuthority;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class VoucherRedemptionReversalServiceTest {
    private final TradeRedemptionRepository repository = mock(TradeRedemptionRepository.class);
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final VoucherRedemptionReversalTransaction transaction =
            mock(VoucherRedemptionReversalTransaction.class);
    private final VoucherRedemptionConfirmationService views =
            mock(VoucherRedemptionConfirmationService.class);
    private final TradeRedemptionEventStore events = mock(TradeRedemptionEventStore.class);
    private final VoucherRedemptionReversalService service = new VoucherRedemptionReversalService(
            repository, authorities, transaction, views, events);

    @Test
    void verifierCannotReverse() {
        when(authorities.requireMerchantOperator()).thenReturn(operator("VERIFIER"));

        BusinessException error = assertThrows(BusinessException.class, () -> service.reverse(
                91, "reverse-key-001", new VoucherRedemptionReversalDTO("顾客确认撤销")));

        assertEquals("REDEMPTION_REVERSAL_FORBIDDEN", error.code());
        verify(transaction, never()).reverse(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void alreadyReversedReturnsCurrentFactWithoutRestoringAgain() {
        when(authorities.requireMerchantOperator()).thenReturn(operator("MANAGER"));
        TradeRedemptionRepository.Redemption current = redemption("REVERSED");
        when(repository.findById(91)).thenReturn(current);
        when(repository.findVoucher(81)).thenReturn(voucher());
        when(repository.findOrder(21)).thenReturn(order());

        service.reverse(91, "reverse-key-001", new VoucherRedemptionReversalDTO("重复请求"));

        verify(views).view(current, voucher(), order());
        verify(transaction, never()).reverse(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());
    }

    private MerchantAuthority operator(String role) {
        return new MerchantAuthority("71", role, "ACTIVE", "10", List.of(), "小王", "门店");
    }
    private TradeRedemptionRepository.Redemption redemption(String status) {
        return new TradeRedemptionRepository.Redemption(91, 81, 21, 31, 10, 71, "三次卡",
                null, "门店", "小王", "MANUAL_CODE", null, status, 333, 33, 66,
                233, 300, 500, 15, 284, "redeem-key-001", "hash",
                LocalDateTime.of(2026, 10, 25, 16, 30),
                "REVERSED".equals(status) ? LocalDateTime.of(2026, 10, 25, 17, 0) : null,
                "REVERSED".equals(status) ? "顾客确认撤销" : null);
    }
    private TradeRedemptionRepository.Voucher voucher() {
        return new TradeRedemptionRepository.Voucher(81, 51, 21, 31, 10, "123456789012", "9012",
                3, 2, 1001, 101, 200, 700, "PARTIALLY_USED", null, null);
    }
    private TradeRedemptionRepository.OrderFact order() {
        return new TradeRedemptionRepository.OrderFact(21, "ROAMLY", "DIRECT", null, null,
                null, LocalDateTime.of(2026, 10, 25, 15, 0),
                LocalDateTime.of(2026, 10, 25, 15, 10));
    }
}
