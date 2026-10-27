package com.roamly.finance;

import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 支持成功、首次失败、持续失败和延迟完成的确定性Mock退款渠道。 */
@Component
public class MockFinanceRefundGateway implements FinanceRefundGateway {
    private final String outcome;

    /** 创建可由环境覆盖默认结果的Mock渠道。 */
    public MockFinanceRefundGateway(@Value("${ray.refund.mock.outcome:SUCCESS}") String outcome) {
        this.outcome = outcome == null ? "SUCCESS" : outcome.trim().toUpperCase(Locale.ROOT);
    }

    /** 根据持久化场景和当前尝试次数返回确定性结果。 */
    @Override
    public FinanceRefundGatewayResult refund(String idempotencyKey, long amount,
            int attemptNumber, String scenario) {
        String selected = scenario == null || scenario.isBlank()
                ? outcome : scenario.trim().toUpperCase(Locale.ROOT);
        if ("ALWAYS_FAIL".equals(selected)
                || "FAIL_ONCE".equals(selected) && attemptNumber == 1) {
            return new FinanceRefundGatewayResult(
                    FinanceRefundGatewayResult.Status.RETRYABLE_FAILURE, null,
                    "MOCK_REFUND_FAILED", "Mock 渠道模拟退款失败");
        }
        if ("DELAYED".equals(selected) && attemptNumber == 1) {
            return new FinanceRefundGatewayResult(
                    FinanceRefundGatewayResult.Status.PENDING, null, null, null);
        }
        return new FinanceRefundGatewayResult(FinanceRefundGatewayResult.Status.SUCCESS,
                "MOCK-REFUND-" + idempotencyKey, null, null);
    }
}
