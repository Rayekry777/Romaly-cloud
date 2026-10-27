package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

/** 固定先领取、后事务外渠道调用、最后结果事务的顺序。 */
class FinanceSettlementExecutionWorkerTest {
    @Test void invokesGatewayBetweenLeaseAndResultTransaction() {
        var leases = mock(FinanceSettlementExecutionLeaseService.class);
        var gateway = mock(FinanceSettlementGateway.class);
        var results = mock(FinanceSettlementExecutionResultTransaction.class);
        var task = new FinanceSettlementExecutionTask(
                101L, "settlement:7:2026-10-27", 870, 1, "SUCCESS");
        var result = new FinanceSettlementGatewayResult(
                FinanceSettlementGatewayResult.Status.SUCCESS, "MOCK-91", null);
        when(leases.claim(101L, "worker-a")).thenReturn(task);
        when(gateway.settle(task.idempotencyKey(), 870, 1, "SUCCESS")).thenReturn(result);
        var worker = new FinanceSettlementExecutionWorker(leases, gateway, results);

        assertTrue(worker.execute(101L, "worker-a"));

        var ordered = inOrder(leases, gateway, results);
        ordered.verify(leases).claim(101L, "worker-a");
        ordered.verify(gateway).settle(task.idempotencyKey(), 870, 1, "SUCCESS");
        ordered.verify(results).apply(101L, "worker-a", result);
    }
}
