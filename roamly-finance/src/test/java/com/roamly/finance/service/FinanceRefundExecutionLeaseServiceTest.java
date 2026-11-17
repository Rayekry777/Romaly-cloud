package com.roamly.finance.service;

import com.roamly.finance.repository.FinanceRefundRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** 固定租约原子领取、实际尝试次数和执行中状态推进。 */
class FinanceRefundExecutionLeaseServiceTest {
    private final FinanceRefundRepository repository = mock(FinanceRefundRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-27T04:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private final FinanceRefundExecutionLeaseService service =
            new FinanceRefundExecutionLeaseService(repository, clock, 30);

    @Test void returnsNullWhenAnotherWorkerOwnsTheAttempt() {
        assertNull(service.claim(101L, "worker-a"));
        verify(repository).claimAttempt(101L, "worker-a", 30, time());
    }

    @Test void claimsShortLeaseAndBuildsTransactionFreeGatewaySnapshot() {
        var attempt = new FinanceRefundRepository.ExecutionAttempt(101L, 91L,
                "refund-exec-91", "PROCESSING", "FAIL_ONCE", 300L, 2,
                "worker-a", time().plusSeconds(30), true);
        when(repository.claimAttempt(101L, "worker-a", 30, time()))
                .thenReturn(1);
        when(repository.findExecutionAttempt(101L)).thenReturn(attempt);
        when(repository.lockRefund(91L)).thenReturn(refund());
        when(repository.markRefundProcessing(91L, time())).thenReturn(1);

        var task = service.claim(101L, "worker-a");

        assertEquals("refund-exec-91", task.idempotencyKey());
        assertEquals(2, task.attemptNumber());
        verify(repository).markRefundProcessing(91L, time());
        verify(repository).markItemsProcessing(91L, time());
    }

    private FinanceRefundRepository.Refund refund() {
        return new FinanceRefundRepository.Refund(91L, 81L, 71L, 7L, 10L,
                300L, "PROCESSING", "OTHER", null, "双人餐", "MOCK", "CONSUMER",
                null, null, null, null, "MANUAL_APPROVED", "WAITING_EXECUTION", null,
                null, null, 0, null, null, null, 3, time(), null, time());
    }
    private LocalDateTime time() { return LocalDateTime.of(2026, 10, 27, 12, 0); }
}
