package com.roamly.clients.trade;

import com.roamly.api.trade.ManagedRefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** finance只可通过独立服务身份预占商户或管理员来源的退款券。 */
@FeignClient(name = "roamly-trade", contextId = "tradeManagedRefundClient",
        url = "${ray.trade.managed-refund-url:}",
        configuration = TradeManagedRefundClientConfiguration.class)
public interface TradeManagedRefundClient {
    /** 在finance发起的Seata事务中锁定并推进管理来源退款券。 */
    @PostMapping("/internal/v1/refunds/managed-reservations")
    RefundReservationReceipt reserve(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("TX_XID") String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody ManagedRefundReservationCommand command);
}
