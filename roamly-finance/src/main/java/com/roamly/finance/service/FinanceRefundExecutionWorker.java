package com.roamly.finance.service;

import com.roamly.finance.channel.FinanceRefundGateway;
import com.roamly.finance.channel.FinanceRefundGatewayResult;
import com.roamly.finance.dto.FinanceRefundExecutionTask;
import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.transaction.FinanceRefundExecutionResultTransaction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 编排短租约事务、事务外渠道调用和独立全局结果事务。 */
@Service
public class FinanceRefundExecutionWorker {
    private static final Logger log = LoggerFactory.getLogger(FinanceRefundExecutionWorker.class);
    private final FinanceRefundExecutionLeaseService leases;
    private final FinanceRefundExecutionResultTransaction results;
    private final FinanceRefundGateway gateway;
    private final FinanceRefundEventStore events;

    /** 创建不跨渠道调用持有事务的退款Worker。 */
    public FinanceRefundExecutionWorker(FinanceRefundExecutionLeaseService leases,
            FinanceRefundExecutionResultTransaction results, FinanceRefundGateway gateway,
            FinanceRefundEventStore events) {
        this.leases = leases; this.results = results; this.gateway = gateway; this.events = events;
    }

    /** 执行一次到期尝试；重复唤醒未取得租约时安全返回。 */
    public boolean execute(long attemptId, String workerId) {
        String leaseToken = "lease-" + java.util.UUID.randomUUID();
        FinanceRefundExecutionTask task = leases.claim(attemptId, leaseToken);
        if (task == null) return false;
        FinanceRefundGatewayResult result;
        try {
            result = gateway.refund(task.idempotencyKey(), task.requestAmount(),
                    task.attemptNumber(), task.mockScenario());
        } catch (RuntimeException exception) {
            log.warn("[退款执行] 渠道调用异常，attemptId={}，attemptNumber={}",
                    task.attemptId(), task.attemptNumber(), exception);
            result = new FinanceRefundGatewayResult(
                    FinanceRefundGatewayResult.Status.RETRYABLE_FAILURE, null,
                    "MOCK_GATEWAY_EXCEPTION", exception.getMessage());
        }
        try {
            FinanceRefundExecutionResultTransaction.Outcome outcome =
                    results.apply(task.attemptId(), leaseToken, result);
            if (outcome.applied()) events.markGlobalCommitted(outcome.xid());
        } catch (RuntimeException exception) {
            // 渠道结果依靠固定幂等键可安全重放；租约超时后扫描任务会恢复。
            log.error("[退款执行] 渠道结果提交失败，等待租约恢复，attemptId={}",
                    task.attemptId(), exception);
        }
        return true;
    }
}
