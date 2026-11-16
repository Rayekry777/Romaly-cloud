package com.roamly.finance;

import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 支持成功、首次失败和持续失败的确定性Mock结算渠道。 */
@Component
public class MockFinanceSettlementGateway implements FinanceSettlementGateway {
    private final String outcome;
    private final long slowOnceMillis;

    public MockFinanceSettlementGateway(
            @Value("${ray.settlement.mock.outcome:SUCCESS}") String outcome,
            @Value("${ray.settlement.mock.slow-once-millis:60000}") long slowOnceMillis) {
        this.outcome = outcome == null ? "SUCCESS" : outcome.trim().toUpperCase(Locale.ROOT);
        this.slowOnceMillis = Math.max(1, Math.min(300_000, slowOnceMillis));
    }

    MockFinanceSettlementGateway(String outcome) { this(outcome, 60_000); }

    @Override
    public FinanceSettlementGatewayResult settle(String idempotencyKey, long amount,
            int attemptNumber, String scenario) {
        String selected = scenario == null || scenario.isBlank()
                ? outcome : scenario.trim().toUpperCase(Locale.ROOT);
        if ("ALWAYS_FAIL".equals(selected)
                || "FAIL_ONCE".equals(selected) && attemptNumber == 1) {
            return new FinanceSettlementGatewayResult(
                    FinanceSettlementGatewayResult.Status.RETRYABLE_FAILURE, null,
                    "Mock 渠道模拟结算失败");
        }
        if ("SLOW_ONCE".equals(selected) && attemptNumber == 1) {
            try {
                Thread.sleep(slowOnceMillis);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return new FinanceSettlementGatewayResult(
                        FinanceSettlementGatewayResult.Status.RETRYABLE_FAILURE, null,
                        "Mock 渠道调用被中断");
            }
        }
        return new FinanceSettlementGatewayResult(FinanceSettlementGatewayResult.Status.SUCCESS,
                "MOCK-SETTLEMENT-" + idempotencyKey, null);
    }
}
