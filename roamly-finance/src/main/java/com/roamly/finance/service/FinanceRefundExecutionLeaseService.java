package com.roamly.finance.service;

import com.roamly.finance.dto.FinanceRefundExecutionTask;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 在独立短事务中领取退款任务，渠道调用不占用数据库事务。 */
@Service
public class FinanceRefundExecutionLeaseService {
    private final FinanceRefundRepository refunds;
    private final Clock clock;
    private final int leaseSeconds;

    /** 创建使用配置租约时长的领取服务。 */
    public FinanceRefundExecutionLeaseService(FinanceRefundRepository refunds, Clock clock,
            @Value("${ray.refund.lease-seconds:30}") int leaseSeconds) {
        this.refunds = refunds; this.clock = clock;
        this.leaseSeconds = Math.max(5, Math.min(300, leaseSeconds));
    }

    /** 原子领取一次任务；未取得执行权时返回空。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FinanceRefundExecutionTask claim(long attemptId, String workerId) {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        if (refunds.claimAttempt(attemptId, workerId, leaseSeconds, now) != 1) {
            return null;
        }
        FinanceRefundRepository.ExecutionAttempt attempt = refunds.findExecutionAttempt(attemptId);
        if (attempt == null) return null;
        FinanceRefundRepository.Refund refund = refunds.lockRefund(attempt.refundId());
        if (refund == null) {
            refunds.requireManualAttempt(attemptId, null, "REFUND_APPLICATION_MISSING",
                    "退款执行任务缺少申请主记录", now);
            return null;
        }
        if (refunds.markRefundProcessing(refund.id(), now) != 1) {
            throw FinanceBusinessException.conflict("REFUND_EXECUTION_STATE_CONFLICT",
                    "退款执行状态已变化");
        }
        refunds.markItemsProcessing(refund.id(), now);
        return new FinanceRefundExecutionTask(attempt.id(), attempt.idempotencyKey(),
                attempt.requestAmount(), attempt.retryCount(), attempt.mockScenario());
    }
}
