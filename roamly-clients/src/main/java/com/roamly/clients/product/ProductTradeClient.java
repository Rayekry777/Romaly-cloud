package com.roamly.clients.product;

import com.roamly.api.product.ProductGlobalOutcomeCommand;
import com.roamly.api.product.ProductPurchaseSnapshot;
import com.roamly.api.product.ProductRedemptionSnapshot;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.api.product.ProductQuantityReceipt;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** trade访问product交易权威事实的固定签名客户端。 */
@FeignClient(name = "roamly-product", contextId = "productTradeClient",
        url = "${ray.product.trade-url:}", configuration = ProductTradeClientConfiguration.class)
public interface ProductTradeClient {
    /** 用无查询串的固定签名GET一次读取至多100个商品的展示字段。 */
    @GetMapping("/internal/v1/products/order-presentations/{productIds}")
    java.util.List<com.roamly.api.product.ProductOrderPresentation> orderPresentations(
            @PathVariable("productIds") String productIds,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 读取订单详情商品当前摘要，不判断商品是否可购买。 */
    @GetMapping("/internal/v1/products/{productId}/order-summary")
    com.roamly.api.product.ProductOrderSummary orderSummary(@PathVariable("productId") String productId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @GetMapping("/internal/v1/products/{productId}/purchase-snapshot")
    ProductPurchaseSnapshot snapshot(@PathVariable("productId") String productId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @GetMapping("/internal/v1/products/{productId}/redemption-snapshot")
    ProductRedemptionSnapshot redemptionSnapshot(@PathVariable("productId") String productId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping("/internal/v1/products/{productId}/stock-reservations")
    ProductQuantityReceipt reserve(@PathVariable("productId") String productId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "TX_XID", required = false) String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody ProductQuantityCommand command);

    @PostMapping("/internal/v1/products/{productId}/stock-restorations")
    ProductQuantityReceipt restore(@PathVariable("productId") String productId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "TX_XID", required = false) String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody ProductQuantityCommand command);

    @PostMapping("/internal/v1/products/{productId}/sales-confirmations")
    ProductQuantityReceipt confirmSold(@PathVariable("productId") String productId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "TX_XID", required = false) String xid,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody ProductQuantityCommand command);

    /** 全局事务切面成功返回后，幂等开放同XID的product Outbox。 */
    @PostMapping("/internal/v1/products/outbox/global-commits")
    void confirmGlobalCommit(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody ProductGlobalOutcomeCommand command);
}
