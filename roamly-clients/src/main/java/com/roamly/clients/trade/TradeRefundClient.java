package com.roamly.clients.trade;

import com.roamly.api.trade.RefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.api.trade.RefundDecisionCommand;
import com.roamly.api.trade.RefundDecisionReceipt;
import com.roamly.api.trade.RefundExecutionResultCommand;
import com.roamly.api.trade.RefundExecutionResultReceipt;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** finance只可调用trade退款券预占命令，不获得订单或券实体。 */
@FeignClient(name = "roamly-trade", contextId = "tradeRefundClient",
        url = "${ray.trade.refund-url:}", configuration = TradeRefundClientConfiguration.class)
public interface TradeRefundClient {
    /** 在finance发起的Seata事务中锁定并推进消费者退款券。 */
    @PostMapping("/internal/v1/refunds/reservations")
    RefundReservationReceipt reserve(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("TX_XID") String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody RefundReservationCommand command);

    /** 在finance发起的Seata事务中确认审批或释放驳回券。 */
    @PostMapping("/internal/v1/refunds/decisions")
    RefundDecisionReceipt decide(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("TX_XID") String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody RefundDecisionCommand command);

    /** 在finance结果事务中推进券与订单售后终态。 */
    @PostMapping("/internal/v1/refunds/results")
    RefundExecutionResultReceipt applyResult(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("TX_XID") String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody RefundExecutionResultCommand command);
}
