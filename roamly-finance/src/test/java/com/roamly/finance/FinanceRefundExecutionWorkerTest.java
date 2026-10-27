package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

/** 固定租约提交、事务外渠道调用和结果事务的编排顺序。 */
class FinanceRefundExecutionWorkerTest {
    @Test void callsGatewayOnlyAfterLeaseAndConfirmsOutboxAfterResult() {
        var leases = mock(FinanceRefundExecutionLeaseService.class);
        var results = mock(FinanceRefundExecutionResultTransaction.class);
        var gateway = mock(FinanceRefundGateway.class);
        var events = mock(FinanceRefundEventStore.class);
        var task = new FinanceRefundExecutionTask(101L, "refund-exec-91", 300L, 1, "SUCCESS");
        var result = new FinanceRefundGatewayResult(
                FinanceRefundGatewayResult.Status.SUCCESS, "MOCK-91", null, null);
        when(leases.claim(101L, "worker-a")).thenReturn(task);
        when(gateway.refund("refund-exec-91", 300L, 1, "SUCCESS")).thenReturn(result);
        when(results.apply(101L, "worker-a", result)).thenReturn(
                new FinanceRefundExecutionResultTransaction.Outcome(true, "xid-91"));
        var worker = new FinanceRefundExecutionWorker(leases, results, gateway, events);

        assertTrue(worker.execute(101L, "worker-a"));

        var ordered = inOrder(leases, gateway, results, events);
        ordered.verify(leases).claim(101L, "worker-a");
        ordered.verify(gateway).refund("refund-exec-91", 300L, 1, "SUCCESS");
        ordered.verify(results).apply(101L, "worker-a", result);
        ordered.verify(events).markGlobalCommitted("xid-91");
    }
}
