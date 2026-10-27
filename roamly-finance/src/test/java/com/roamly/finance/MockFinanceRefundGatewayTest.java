package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

/** 固定Mock渠道四种场景与固定渠道幂等单号。 */
class MockFinanceRefundGatewayTest {
    @Test void failOnceThenSucceedsWithStableProviderNumber() {
        var gateway = new MockFinanceRefundGateway("SUCCESS");
        assertEquals(FinanceRefundGatewayResult.Status.RETRYABLE_FAILURE,
                gateway.refund("refund-91", 300, 1, "FAIL_ONCE").status());
        var result = gateway.refund("refund-91", 300, 2, "FAIL_ONCE");
        assertEquals(FinanceRefundGatewayResult.Status.SUCCESS, result.status());
        assertEquals("MOCK-REFUND-refund-91", result.providerRefundNo());
    }

    @Test void delayedFirstAttemptRemainsPending() {
        assertEquals(FinanceRefundGatewayResult.Status.PENDING,
                new MockFinanceRefundGateway("DELAYED")
                        .refund("refund-91", 300, 1, null).status());
    }
}
