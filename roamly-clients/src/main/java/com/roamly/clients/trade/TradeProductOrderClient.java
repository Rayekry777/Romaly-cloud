package com.roamly.clients.trade;

import com.roamly.api.trade.ProductOrderExistence;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

/** product只读trade商品订单存在性，不获得订单实体或订单数量。 */
@FeignClient(name = "roamly-trade", contextId = "tradeProductOrderClient",
        url = "${ray.trade.product-order-url:}", configuration = TradeProductOrderClientConfiguration.class)
public interface TradeProductOrderClient {
    /** 查询指定商品是否已经产生订单。 */
    @GetMapping("/internal/v1/products/{productId}/order-existence")
    ProductOrderExistence query(
            @PathVariable("productId") String productId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
