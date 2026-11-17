package com.roamly.clients.finance;

import com.roamly.api.finance.PaymentCaptureCommand;
import com.roamly.api.finance.PaymentCaptureReceipt;
import com.roamly.api.finance.PaymentResolutionReceipt;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** trade访问finance支付事实的固定签名客户端。 */
@FeignClient(name = "roamly-finance", contextId = "financePaymentClient",
        url = "${ray.finance.payment-url:}", configuration = FinancePaymentClientConfiguration.class)
public interface FinancePaymentClient {
    @GetMapping("/internal/v1/payments/orders/{orderId}/resolutions/{resolutionKey}")
    PaymentResolutionReceipt resolve(
            @PathVariable("orderId") String orderId,
            @PathVariable("resolutionKey") String resolutionKey,
            @RequestHeader(value = "TX_XID", required = false) String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping("/internal/v1/payments/captures")
    PaymentCaptureReceipt capture(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "TX_XID", required = false) String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody PaymentCaptureCommand command);
}
