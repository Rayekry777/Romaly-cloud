package com.roamly.finance.channel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

/** 固定Mock结算在进程故障恢复时复用渠道幂等键。 */
class MockFinanceSettlementGatewayTest {
    @Test void productionComponentHasOneUnambiguousConstructor() {
        assertEquals(1, MockFinanceSettlementGateway.class.getDeclaredConstructors().length);
    }

    @Test void slowOnceUsesTheSameProviderReferenceOnRecoveryAttempt() {
        var gateway = new MockFinanceSettlementGateway("SUCCESS", 1);
        var first = gateway.settle("settlement-91", 300, 1, "SLOW_ONCE");
        var recovered = gateway.settle("settlement-91", 300, 2, "SLOW_ONCE");
        assertEquals(FinanceSettlementGatewayResult.Status.SUCCESS, first.status());
        assertEquals(FinanceSettlementGatewayResult.Status.SUCCESS, recovered.status());
        assertEquals(first.providerReference(), recovered.providerReference());
    }
}
