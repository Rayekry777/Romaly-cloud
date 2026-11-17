package com.roamly.finance.transaction;

import com.roamly.finance.channel.FinanceSettlementGatewayResult;
import com.roamly.finance.event.FinanceSettlementEventStore;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceSettlementCommandRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 仅允许当前有效租约在独立本地事务中提交结算渠道结果。 */
@Component
public class FinanceSettlementExecutionResultTransaction {
    private final FinanceSettlementCommandRepository settlements;
    private final FinanceSettlementEventStore events;
    private final Clock clock;

    public FinanceSettlementExecutionResultTransaction(
            FinanceSettlementCommandRepository settlements,
            FinanceSettlementEventStore events, Clock clock) {
        this.settlements = settlements; this.events = events; this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean apply(long attemptId, String workerId, FinanceSettlementGatewayResult result) {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        var attempt = settlements.findAttempt(attemptId, true);
        if (attempt == null || !"PROCESSING".equals(attempt.status())
                || !Objects.equals(workerId, attempt.leaseOwner())
                || !attempt.leaseActive()) {
            return false;
        }
        var batch = settlements.lockBatch(attempt.batchId());
        if (batch == null || !"PROCESSING".equals(batch.status())) return false;
        if (result.status() == FinanceSettlementGatewayResult.Status.SUCCESS) {
            requireOne(settlements.completeAttempt(attempt.id(), result.providerReference(), now));
            requireOne(settlements.completeBatch(batch.id(), now));
            events.appendResult(batch, "SUCCEEDED", null, now);
        } else {
            requireOne(settlements.failAttempt(attempt.id(), result.failureReason(), now));
            requireOne(settlements.failBatch(batch.id(), result.failureReason(), now));
            events.appendResult(batch, "FAILED", result.failureReason(), now);
        }
        return true;
    }

    private void requireOne(int updated) {
        if (updated != 1) throw FinanceBusinessException.conflict(
                "SETTLEMENT_EXECUTION_STATE_CONFLICT", "结算执行状态已变化");
    }
}
