package com.roamly.clients.trade;

import com.roamly.api.trade.ConsumerRefundOrderResolution;
import com.roamly.api.trade.MerchantRefundCandidateSnapshot;
import com.roamly.api.trade.RefundOrderReference;
import com.roamly.api.trade.RefundVoucherCodeResolution;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

/** finance查询trade退款候选事实的最小只读客户端。 */
@FeignClient(name = "roamly-trade", contextId = "tradeRefundReadClient",
        url = "${ray.trade.refund-read-url:}", configuration = TradeRefundReadClientConfiguration.class)
public interface TradeRefundReadClient {
    /** 不加业务锁地解析消费者自有券所属订单，供finance先取得订单协调锁。 */
    @GetMapping("/internal/v1/refund-read/consumers/{userId}/vouchers/{voucherId}/order")
    ConsumerRefundOrderResolution resolveConsumerOrder(@PathVariable("userId") String userId,
            @PathVariable("voucherId") String voucherId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 按订单ID优先、完整券码HMAC其次定位本店候选订单。 */
    @GetMapping("/internal/v1/refunds/merchant-candidates/shops/{shopId}/keys/{orderId}/{codeHash}")
    MerchantRefundCandidateSnapshot candidate(@PathVariable("shopId") String shopId,
            @PathVariable("orderId") String orderId,
            @PathVariable("codeHash") String codeHash,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 批量读取退款展示所需的订单与当前商品引用。 */
    @GetMapping("/internal/v1/refunds/order-references/{orderIds}")
    List<RefundOrderReference> orderReferences(@PathVariable("orderIds") String orderIds,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 在本店范围内将完整券码HMAC解析为券ID。 */
    @GetMapping("/internal/v1/refunds/voucher-code-resolutions/shops/{shopId}/hashes/{codeHash}")
    RefundVoucherCodeResolution resolveVoucher(@PathVariable("shopId") String shopId,
            @PathVariable("codeHash") String codeHash,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
