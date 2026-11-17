package com.roamly.trade.transaction;

import com.roamly.trade.event.TradeRedemptionEventStore;
import com.roamly.trade.repository.TradeRedemptionRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.finance.RedemptionReversalReceipt;
import com.roamly.api.merchant.MerchantAuthority;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

class VoucherRedemptionReversalTransactionTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 25, 17, 0);
    private final TradeRedemptionRepository repository = mock(TradeRedemptionRepository.class);
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final TradeRedemptionEventStore events = mock(TradeRedemptionEventStore.class);
    private final VoucherRedemptionReversalTransaction transaction =
            new VoucherRedemptionReversalTransaction(repository, authorities, events,
                    Clock.fixed(Instant.parse("2026-10-25T09:00:00Z"), ZoneId.of("Asia/Shanghai")));

    @Test
    void restoresSingleUseVoucherAndAppendsInverseLedgerAndMonotonicEvent() {
        TradeRedemptionRepository.Redemption succeeded = redemption("SUCCEEDED", null, null);
        TradeRedemptionRepository.Redemption reversed = redemption("REVERSED", NOW, "顾客确认撤销");
        when(repository.lockById(91)).thenReturn(succeeded);
        when(repository.lockVoucher(81)).thenReturn(voucher());
        when(repository.findOrder(21)).thenReturn(order());
        when(repository.nextVoucherEventVersion(81)).thenReturn(2);
        when(authorities.reverseRedemption(org.mockito.ArgumentMatchers.eq("reversal:91"), any()))
                .thenReturn(new RedemptionReversalReceipt("91", -299L, 15L, NOW));
        when(repository.restoreVoucher(81, 0, 1, "UNUSED", NOW)).thenReturn(1);
        when(repository.reverse(91, 71, "顾客确认撤销", NOW)).thenReturn(1);
        when(repository.findById(91)).thenReturn(reversed);
        when(authorities.requestId()).thenReturn("request-91");

        var result = transaction.reverse(91, operator(), "顾客确认撤销");

        assertTrue(result.changed());
        assertEquals(1, result.remainingUseCount());
        verify(repository).restoreVoucher(81, 0, 1, "UNUSED", NOW);
        verify(events).appendReversed(reversed, 1, 2, "request-91", null);
    }

    private MerchantAuthority operator() {
        return new MerchantAuthority("71", "MANAGER", "ACTIVE", "10", List.of(), "小王", "门店");
    }
    private TradeRedemptionRepository.Voucher voucher() {
        return new TradeRedemptionRepository.Voucher(81, 51, 21, 31, 10, "123456789012", "9012",
                1, 0, 1001, 101, 200, 700, "USED", null, null);
    }
    private TradeRedemptionRepository.OrderFact order() {
        return new TradeRedemptionRepository.OrderFact(21, "ROAMLY", "DIRECT", null, null,
                null, LocalDateTime.of(2026, 10, 25, 15, 0),
                LocalDateTime.of(2026, 10, 25, 15, 10));
    }
    private TradeRedemptionRepository.Redemption redemption(String status,
            LocalDateTime reversedAt, String reason) {
        return new TradeRedemptionRepository.Redemption(91, 81, 21, 31, 10, 71, "单次券",
                null, "门店", "小王", "MANUAL_CODE", null, status, 1001, 101, 200,
                700, 900, 500, 45, 855, "redeem-key-001", "hash",
                LocalDateTime.of(2026, 10, 25, 16, 30), reversedAt, reason);
    }
}
