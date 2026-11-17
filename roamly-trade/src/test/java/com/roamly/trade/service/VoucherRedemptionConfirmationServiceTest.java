package com.roamly.trade.service;

import com.roamly.trade.event.TradeRedemptionEventStore;
import com.roamly.trade.repository.RedemptionPreviewStore;
import com.roamly.trade.repository.TradeRedemptionRepository;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.VoucherRedemptionTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.dto.VoucherRedemptionConfirmDTO;
import com.roamly.trade.exception.BusinessException;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.product.ProductRedemptionSnapshot;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class VoucherRedemptionConfirmationServiceTest {
    private final TradeRedemptionRepository repository = mock(TradeRedemptionRepository.class);
    private final RedemptionPreviewStore previews = mock(RedemptionPreviewStore.class);
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final VoucherRedemptionTransaction transaction = mock(VoucherRedemptionTransaction.class);
    private final TradeRedemptionEventStore events = mock(TradeRedemptionEventStore.class);
    private final VoucherRedemptionConfirmationService service = new VoucherRedemptionConfirmationService(
            repository, previews, authorities, transaction, events);

    @Test
    void rejectsInvalidIdempotencyKeyBeforeAuthorityCalls() {
        BusinessException exception = assertThrows(BusinessException.class, () -> service.confirm(
                "short", new VoucherRedemptionConfirmDTO("token")));
        assertEquals("IDEMPOTENCY_KEY_INVALID", exception.code());
        verify(authorities, never()).requireMerchantOperator();
    }

    @Test
    void idempotentReplayDoesNotReadConsumedPreviewAgain() {
        when(authorities.requireMerchantOperator()).thenReturn(operator());
        when(repository.findByShopAndKey(10, "redeem-key-001")).thenReturn(redemption());
        when(repository.findVoucher(81)).thenReturn(voucher(1));
        when(repository.findOrder(21)).thenReturn(order());

        var result = service.confirm("redeem-key-001", new VoucherRedemptionConfirmDTO("gone"));

        assertEquals("91", result.id());
        assertEquals(1, result.remainingUseCount());
        assertEquals("123456789012", result.voucherCode());
        assertEquals("可撤销核销", result.statusLabel());
        verify(previews, never()).require("gone");
    }

    @Test
    void commitsOutboxAndConsumesPreviewOnlyAfterSuccessfulGlobalCall() {
        when(authorities.requireMerchantOperator()).thenReturn(operator());
        when(previews.require("token")).thenReturn(new RedemptionPreviewStore.Context(
                81, "10", "71", "QR_CODE"));
        when(repository.findVoucher(81)).thenReturn(voucher(2));
        when(authorities.redemptionProduct(31L)).thenReturn(product());
        when(transaction.redeem(81, operator(), product(), "QR_CODE", "redeem-key-001",
                VoucherRedemptionConfirmationService.sha256("token"))).thenReturn(
                new VoucherRedemptionTransaction.Outcome(redemption(), voucher(2), order(), 1, "xid-1"));

        var result = service.confirm("redeem-key-001", new VoucherRedemptionConfirmDTO("token"));

        assertEquals(1, result.remainingUseCount());
        verify(events).markGlobalCommitted("xid-1");
        verify(previews).consume("token");
    }

    @Test
    void rejectsPreviewOwnedByAnotherOperator() {
        when(authorities.requireMerchantOperator()).thenReturn(operator());
        when(previews.require("token")).thenReturn(new RedemptionPreviewStore.Context(
                81, "10", "72", "MANUAL_CODE"));
        BusinessException exception = assertThrows(BusinessException.class, () -> service.confirm(
                "redeem-key-001", new VoucherRedemptionConfirmDTO("token")));
        assertEquals("REDEMPTION_PREVIEW_FORBIDDEN", exception.code());
        verify(transaction, never()).redeem(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    private MerchantAuthority operator() {
        return new MerchantAuthority("71", "VERIFIER", "ACTIVE", "10", List.of(), "小王", "门店");
    }
    private ProductRedemptionSnapshot product() {
        return new ProductRedemptionSnapshot("31", "10", "三次卡", "MULTI_USE", "次卡",
                "共 3 次", "30 天", "不可叠加", "41");
    }
    private TradeRedemptionRepository.Voucher voucher(int remaining) {
        return new TradeRedemptionRepository.Voucher(81, 51, 21, 31, 10, "123456789012", "9012", 3,
                remaining, 1001, 101, 200, 700, "PARTIALLY_USED", null, null);
    }
    private TradeRedemptionRepository.OrderFact order() {
        return new TradeRedemptionRepository.OrderFact(21, "ROAMLY", "DIRECT", null, null,
                null, LocalDateTime.of(2026, 10, 25, 15, 0), LocalDateTime.of(2026, 10, 25, 15, 10));
    }
    private TradeRedemptionRepository.Redemption redemption() {
        return new TradeRedemptionRepository.Redemption(91, 81, 21, 31, 10, 71, "三次卡",
                null, "门店", "小王", "MANUAL_CODE", null, "SUCCEEDED", 333, 33, 66,
                233, 300, 500, 15, 284, "redeem-key-001", "hash",
                LocalDateTime.of(2026, 10, 25, 16, 30), null, null);
    }
}
