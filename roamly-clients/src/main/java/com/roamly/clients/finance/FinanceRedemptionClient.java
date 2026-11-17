package com.roamly.clients.finance;

import com.roamly.api.finance.RedemptionRecognitionCommand;
import com.roamly.api.finance.RedemptionRecognitionReceipt;
import com.roamly.api.finance.RedemptionReversalCommand;
import com.roamly.api.finance.RedemptionReversalReceipt;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** trade访问finance核销收入命令的独立最小权限客户端。 */
@FeignClient(name = "roamly-finance", contextId = "financeRedemptionClient",
        url = "${ray.finance.redemption-url:}", configuration = FinanceRedemptionClientConfiguration.class)
public interface FinanceRedemptionClient {
    @PostMapping("/internal/v1/redemptions/recognitions")
    RedemptionRecognitionReceipt recognize(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("TX_XID") String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody RedemptionRecognitionCommand command);

    @PostMapping("/internal/v1/redemptions/reversals")
    RedemptionReversalReceipt reverse(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("TX_XID") String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody RedemptionReversalCommand command);
}
