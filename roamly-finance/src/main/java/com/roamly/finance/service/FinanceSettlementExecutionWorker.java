package com.roamly.finance.service;

import com.roamly.finance.channel.FinanceSettlementGateway;
import com.roamly.finance.channel.FinanceSettlementGatewayResult;
import com.roamly.finance.transaction.FinanceSettlementExecutionResultTransaction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 编排结算租约、事务外渠道调用与独立结果事务。 */
@Service
public class FinanceSettlementExecutionWorker {
    private static final Logger log = LoggerFactory.getLogger(FinanceSettlementExecutionWorker.class);
    private final FinanceSettlementExecutionLeaseService leases;
    private final FinanceSettlementGateway gateway;
    private final FinanceSettlementExecutionResultTransaction results;

    public FinanceSettlementExecutionWorker(FinanceSettlementExecutionLeaseService leases,
            FinanceSettlementGateway gateway,
            FinanceSettlementExecutionResultTransaction results) {
        this.leases = leases; this.gateway = gateway; this.results = results;
    }

    public boolean execute(long attemptId, String workerId) {
        var task = leases.claim(attemptId, workerId);
        if (task == null) return false;
        FinanceSettlementGatewayResult result;
        try {
            result = gateway.settle(task.idempotencyKey(), task.amount(),
                    task.attemptNumber(), task.scenario());
        } catch (RuntimeException exception) {
            log.warn("[结算执行] 渠道调用异常，attemptId={}", task.attemptId(), exception);
            result = new FinanceSettlementGatewayResult(
                    FinanceSettlementGatewayResult.Status.RETRYABLE_FAILURE, null,
                    exception.getMessage());
        }
        try {
            results.apply(task.attemptId(), workerId, result);
        } catch (RuntimeException exception) {
            log.error("[结算执行] 结果提交失败，等待租约恢复，attemptId={}",
                    task.attemptId(), exception);
        }
        return true;
    }
}
