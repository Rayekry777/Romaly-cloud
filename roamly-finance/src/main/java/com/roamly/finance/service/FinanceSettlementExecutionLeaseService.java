package com.roamly.finance.service;

import com.roamly.finance.dto.FinanceSettlementExecutionTask;
import com.roamly.finance.repository.FinanceSettlementCommandRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 在独立短事务中领取结算尝试，出款调用不占用数据库事务。 */
@Service
public class FinanceSettlementExecutionLeaseService {
    private final FinanceSettlementCommandRepository settlements;
    private final Clock clock;
    private final int leaseSeconds;

    public FinanceSettlementExecutionLeaseService(FinanceSettlementCommandRepository settlements,
            Clock clock, @Value("${ray.settlement.lease-seconds:30}") int leaseSeconds) {
        this.settlements = settlements; this.clock = clock;
        this.leaseSeconds = Math.max(5, Math.min(300, leaseSeconds));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FinanceSettlementExecutionTask claim(long attemptId, String workerId) {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        if (settlements.claimAttempt(attemptId, workerId, leaseSeconds, now) != 1) {
            return null;
        }
        var attempt = settlements.findAttempt(attemptId, false);
        if (attempt == null) return null;
        return new FinanceSettlementExecutionTask(attempt.id(), attempt.idempotencyKey(),
                attempt.requestAmount(), attempt.retryCount(), attempt.mockScenario());
    }
}
