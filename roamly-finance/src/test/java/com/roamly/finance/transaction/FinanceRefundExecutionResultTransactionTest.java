package com.roamly.finance.transaction;

import com.roamly.finance.channel.FinanceRefundGatewayResult;
import com.roamly.finance.client.FinanceRefundTradeGateway;
import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.repository.FinanceRefundRepository;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.trade.RefundExecutionResultReceipt;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 固定过期租约、成功账本、等待重试和人工处理的结果语义。 */
class FinanceRefundExecutionResultTransactionTest {
    private final FinanceRefundRepository repository = mock(FinanceRefundRepository.class);
    private final FinanceRefundTradeGateway trade = mock(FinanceRefundTradeGateway.class);
    private final FinanceRefundEventStore events = mock(FinanceRefundEventStore.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-27T04:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private final FinanceRefundExecutionResultTransaction transaction =
            new FinanceRefundExecutionResultTransaction(repository, trade, events,
                    identifiers, clock, 3);

    @BeforeEach void bind() {
        RootContext.bind("192.168.126.129:8091:901");
        when(repository.lockRefund(91L)).thenReturn(refund());
        when(repository.findItems(91L)).thenReturn(items());
        when(repository.completeAttempt(anyLong(), any(), any())).thenReturn(1);
        when(repository.completeRefund(anyLong(), any(), any(), any())).thenReturn(1);
        when(repository.completeItems(anyLong(), any())).thenReturn(2);
        when(repository.postponeAttempt(anyLong(), any(), any(), any(), any())).thenReturn(1);
        when(repository.postponeRefund(anyLong(), any(), any(), anyInt(),
                org.mockito.ArgumentMatchers.anyBoolean(), any())).thenReturn(1);
        when(repository.requireManualAttempt(anyLong(), any(), any(), any(), any())).thenReturn(1);
        when(repository.requireManualRefund(anyLong(), any(), any(), anyInt(), any())).thenReturn(1);
        when(repository.findPayment(71L)).thenReturn(
                new FinanceRefundRepository.Payment(61L, "MOCK", "SUCCEEDED"));
        when(repository.updatePaymentRefundStatus(eq(71L),
                org.mockito.ArgumentMatchers.anyBoolean(), any())).thenReturn(1);
        when(identifiers.nextId(any())).thenReturn(1001L, 1002L, 1003L);
    }

    @AfterEach void clear() { if (RootContext.getXID() != null) RootContext.unbind(); }

    @Test void expiredLeaseCannotWriteBack() {
        when(repository.lockExecutionAttempt(101L)).thenReturn(attempt(1, false));
        assertFalse(transaction.apply(101L, "worker-a", success()).applied());
        verify(repository, never()).lockRefund(91L);
    }

    @Test void successCommitsTradePaymentItemsAndImmutableLedgers() {
        when(repository.lockExecutionAttempt(101L)).thenReturn(attempt(1, true));
        when(trade.apply(any(), any())).thenReturn(new RefundExecutionResultReceipt(
                "91", "71", "SUCCEEDED", "PARTIALLY_REFUNDED", false));

        assertTrue(transaction.apply(101L, "worker-a", success()).applied());

        verify(repository).updatePaymentRefundStatus(71L, false, time());
        verify(repository).insertRefundLedger(1001L, 10L, 71L, null,
                "REFUND-91", "REFUND_REVERSED", "DEBIT", -300L, time());
        verify(repository).insertRefundLedger(1002L, 10L, 71L, 82L,
                "REFUND-ITEM-91-202", "REFUND_REVENUE_REVERSED", "DEBIT", -200L, time());
        verify(repository).insertRefundLedger(1003L, 10L, 71L, 82L,
                "REFUND-ITEM-91-202", "SERVICE_FEE_REFUNDED", "CREDIT", 20L, time());
    }

    @Test void pendingResultSchedulesRetryWithoutTouchingTrade() {
        when(repository.lockExecutionAttempt(101L)).thenReturn(attempt(1, true));
        var pending = new FinanceRefundGatewayResult(
                FinanceRefundGatewayResult.Status.PENDING, null, null, null);

        assertTrue(transaction.apply(101L, "worker-a", pending).applied());

        verify(repository).postponeAttempt(101L, null, null, null, time().plusSeconds(10));
        verify(trade, never()).apply(any(), any());
    }

    @Test void exhaustedFailureLeavesVouchersForManualProcessing() {
        when(repository.lockExecutionAttempt(101L)).thenReturn(attempt(3, true));
        when(trade.apply(any(), any())).thenReturn(new RefundExecutionResultReceipt(
                "91", "71", "MANUAL_REQUIRED", "REFUND_FAILED", false));
        var failure = new FinanceRefundGatewayResult(
                FinanceRefundGatewayResult.Status.RETRYABLE_FAILURE, null,
                "MOCK_REFUND_FAILED", "failed");

        assertTrue(transaction.apply(101L, "worker-a", failure).applied());

        verify(repository).requireManualRefund(91L, "MOCK_REFUND_FAILED",
                "failed", 3, time());
        verify(repository).failProcessingItems(91L, time());
        verify(repository, never()).completeItems(anyLong(), any());
    }

    private FinanceRefundGatewayResult success() {
        return new FinanceRefundGatewayResult(FinanceRefundGatewayResult.Status.SUCCESS,
                "MOCK-REFUND-refund-exec-91", null, null);
    }
    private FinanceRefundRepository.ExecutionAttempt attempt(int count, boolean leaseActive) {
        return new FinanceRefundRepository.ExecutionAttempt(101L, 91L, "refund-exec-91",
                "PROCESSING", "SUCCESS", 300L, count, "worker-a",
                time().minusYears(1), leaseActive);
    }
    private FinanceRefundRepository.Refund refund() {
        return new FinanceRefundRepository.Refund(91L, 81L, 71L, 7L, 10L,
                300L, "PROCESSING", "OTHER", null, "双人餐", "MOCK", "CONSUMER",
                null, null, null, null, "MANUAL_APPROVED", "PROCESSING", null,
                time(), null, 1, null, 9L, null, 3, time(), null, time());
    }
    private List<FinanceRefundRepository.Item> items() {
        return List.of(
                new FinanceRefundRepository.Item(201L, 81L, false, 500, 300, 30, 20,
                        0, 100, 0, "PROCESSING", 0, 0),
                new FinanceRefundRepository.Item(202L, 82L, true, 500, 300, 30, 20,
                        20, 200, 0, "PROCESSING", 200, 20));
    }
    private LocalDateTime time() { return LocalDateTime.of(2026, 10, 27, 12, 0); }
}
