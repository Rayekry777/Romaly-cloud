package com.roamly.trade.transaction;

import com.roamly.trade.event.TradeRedemptionEventStore;
import com.roamly.trade.repository.TradeRedemptionRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.trade.exception.BusinessException;
import com.roamly.api.finance.RedemptionRecognitionReceipt;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.product.ProductRedemptionSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

class VoucherRedemptionTransactionTest {
    private final TradeRedemptionRepository repository = mock(TradeRedemptionRepository.class);
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final TradeRedemptionEventStore events = mock(TradeRedemptionEventStore.class);
    private final IdentifierGenerator ids = mock(IdentifierGenerator.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-25T08:30:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private final VoucherRedemptionTransaction transaction = new VoucherRedemptionTransaction(
            repository, authorities, events, ids, clock);

    @Test
    void declaresLocalAndGlobalTransactionBoundary() throws Exception {
        var method = VoucherRedemptionTransaction.class.getMethod("redeem", long.class,
                MerchantAuthority.class, ProductRedemptionSnapshot.class, String.class,
                String.class, String.class);
        assertNotNull(method.getAnnotation(Transactional.class));
        assertEquals("roamly-redeem-voucher", method.getAnnotation(GlobalTransactional.class).name());
    }

    @Test
    void decrementsOneUseAndPersistsFinanceSnapshot() {
        var now = LocalDateTime.of(2026, 10, 25, 16, 30);
        var voucher = new TradeRedemptionRepository.Voucher(81, 51, 21, 31, 10, "123456789012", "9012",
                3, 2, 1001, 101, 200, 700, "PARTIALLY_USED", null, null);
        when(repository.lockVoucher(81)).thenReturn(voucher);
        when(repository.findOrder(21)).thenReturn(new TradeRedemptionRepository.OrderFact(
                21, "ROAMLY", "DIRECT", null, null, null, now.minusHours(1), now.minusMinutes(50)));
        when(ids.nextId(any())).thenReturn(91L);
        when(authorities.recognizeRedemption(eq("redemption:91"), any())).thenReturn(
                new RedemptionRecognitionReceipt("91", 333L, 33L, 66L, 233L,
                        300L, 500, 15L, 284L, now));
        when(repository.decrementVoucher(81, 2, 1, now)).thenReturn(1);
        when(repository.insert(any())).thenReturn(1);
        when(repository.nextVoucherEventVersion(81)).thenReturn(2);

        var outcome = transaction.redeem(81, operator(), product(), "MANUAL_CODE",
                "redeem-key-001", "hash");

        assertEquals(1, outcome.remainingUseCount());
        assertEquals(284L, outcome.redemption().estimatedIncomeAmount());
        verify(repository).insert(any());
        verify(events).append(any(), eq(1), eq(2), any(), any());
    }

    @Test
    void refusesAlreadyUsedPreviewBeforeFinanceOrVoucherWrites() {
        when(repository.findByPreviewHash("hash")).thenReturn(mock(TradeRedemptionRepository.Redemption.class));
        BusinessException exception = assertThrows(BusinessException.class, () -> transaction.redeem(
                81, operator(), product(), "MANUAL_CODE", "redeem-key-001", "hash"));
        assertEquals("REDEMPTION_PREVIEW_EXPIRED", exception.code());
        verifyNoInteractions(authorities, events);
    }

    private MerchantAuthority operator() {
        return new MerchantAuthority("71", "VERIFIER", "ACTIVE", "10", List.of(), "小王", "门店");
    }
    private ProductRedemptionSnapshot product() {
        return new ProductRedemptionSnapshot("31", "10", "三次卡", "MULTI_USE", "次卡",
                "共 3 次", "30 天", "不可叠加", "41");
    }
}
