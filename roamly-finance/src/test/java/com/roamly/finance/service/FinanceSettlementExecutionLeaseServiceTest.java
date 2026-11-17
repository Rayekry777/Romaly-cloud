package com.roamly.finance.service;

import com.roamly.finance.repository.FinanceSettlementCommandRepository;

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

/** 固定结算任务短租约与渠道调用快照。 */
class FinanceSettlementExecutionLeaseServiceTest {
    private final FinanceSettlementCommandRepository repository =
            mock(FinanceSettlementCommandRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-27T04:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private final FinanceSettlementExecutionLeaseService service =
            new FinanceSettlementExecutionLeaseService(repository, clock, 30);

    @Test void returnsNullWhenAnotherWorkerOwnsAttempt() {
        assertNull(service.claim(101L, "worker-a"));
        verify(repository).claimAttempt(101L, "worker-a", 30, time());
    }

    @Test void returnsPersistedAttemptSnapshotAfterClaim() {
        when(repository.claimAttempt(101L, "worker-a", 30, time()))
                .thenReturn(1);
        when(repository.findAttempt(101L, false)).thenReturn(
                new FinanceSettlementCommandRepository.ExecutionAttempt(101L, 91L,
                        "settlement:7:2026-10-27", "PROCESSING", 870, "SUCCESS", 1,
                        "worker-a", time().plusSeconds(30), true));

        var task = service.claim(101L, "worker-a");

        assertEquals("settlement:7:2026-10-27", task.idempotencyKey());
        assertEquals(1, task.attemptNumber());
        assertEquals(870L, task.amount());
    }

    private LocalDateTime time() { return LocalDateTime.of(2026, 10, 27, 12, 0); }
}
