package com.roamly.finance.transaction;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceSettlementCommandRepository;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 在短事务中校验批次并为新幂等键创建一次结算重试尝试。 */
@Component
public class FinanceSettlementRetryTransaction {
    private final FinanceSettlementCommandRepository settlements;
    private final IdentifierGenerator identifiers;
    private final Clock clock;

    public FinanceSettlementRetryTransaction(FinanceSettlementCommandRepository settlements,
            IdentifierGenerator identifiers, Clock clock) {
        this.settlements = settlements; this.identifiers = identifiers; this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RetryAttempt prepare(long batchId, String idempotencyKey) {
        var batch = settlements.lockBatch(batchId);
        if (batch == null) throw FinanceBusinessException.notFound(
                "SETTLEMENT_NOT_FOUND", "结算批次不存在");
        var existing = settlements.findAttemptByKey(idempotencyKey);
        if (existing != null) {
            if (existing.batchId() != batchId) throw FinanceBusinessException.conflict(
                    "IDEMPOTENCY_KEY_CONFLICT", "幂等键已用于其他结算批次");
            return new RetryAttempt(existing.id(), false);
        }
        if ("SUCCEEDED".equals(batch.status())) throw FinanceBusinessException.conflict(
                "SETTLEMENT_ALREADY_SUCCEEDED", "结算已完成");
        if (!"FAILED".equals(batch.status())) throw FinanceBusinessException.conflict(
                "SETTLEMENT_RETRY_IN_PROGRESS", "结算正在处理中");
        long attemptId = identifiers.nextId(this).longValue();
        try {
            settlements.insertAttempt(attemptId, batch.id(), idempotencyKey,
                    batch.totalAmount(), "SUCCESS");
        } catch (DuplicateKeyException race) {
            // 不同批次锁彼此独立，数据库唯一键负责裁决同一幂等键的并发竞争。
            var winner = settlements.lockAttemptByKey(idempotencyKey);
            if (winner == null) throw race;
            if (winner.batchId() != batchId) throw FinanceBusinessException.conflict(
                    "IDEMPOTENCY_KEY_CONFLICT", "幂等键已用于其他结算批次");
            return new RetryAttempt(winner.id(), false);
        }
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        if (settlements.restartFailedBatch(batch.id(), now) != 1) {
            throw FinanceBusinessException.conflict(
                    "SETTLEMENT_EXECUTION_STATE_CONFLICT", "结算执行状态已变化");
        }
        return new RetryAttempt(attemptId, true);
    }

    public record RetryAttempt(long attemptId, boolean created) {}
}
