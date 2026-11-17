package com.roamly.finance.service;

import com.roamly.finance.channel.FinanceRefundGateway;
import com.roamly.finance.channel.FinanceRefundGatewayResult;
import com.roamly.finance.dto.FinanceRefundExecutionTask;
import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.transaction.FinanceRefundExecutionResultTransaction;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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
        when(leases.claim(eq(101L), anyString())).thenReturn(task);
        when(gateway.refund("refund-exec-91", 300L, 1, "SUCCESS")).thenReturn(result);
        when(results.apply(eq(101L), anyString(), eq(result))).thenReturn(
                new FinanceRefundExecutionResultTransaction.Outcome(true, "xid-91"));
        var worker = new FinanceRefundExecutionWorker(leases, results, gateway, events);

        assertTrue(worker.execute(101L, "worker-a"));

        var ordered = inOrder(leases, gateway, results, events);
        var token = org.mockito.ArgumentCaptor.forClass(String.class);
        ordered.verify(leases).claim(eq(101L), token.capture());
        assertNotEquals("worker-a", token.getValue());
        ordered.verify(gateway).refund("refund-exec-91", 300L, 1, "SUCCESS");
        ordered.verify(results).apply(101L, token.getValue(), result);
        ordered.verify(events).markGlobalCommitted("xid-91");
    }

    @Test void sameNodeGetsDifferentLeaseTokenForEachExecution() {
        var leases = mock(FinanceRefundExecutionLeaseService.class);
        var worker = new FinanceRefundExecutionWorker(leases,
                mock(FinanceRefundExecutionResultTransaction.class), mock(FinanceRefundGateway.class),
                mock(FinanceRefundEventStore.class));
        worker.execute(101L, "worker-a");
        worker.execute(101L, "worker-a");
        var tokens = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(leases, org.mockito.Mockito.times(2)).claim(eq(101L), tokens.capture());
        assertNotEquals(tokens.getAllValues().get(0), tokens.getAllValues().get(1));
    }
}
