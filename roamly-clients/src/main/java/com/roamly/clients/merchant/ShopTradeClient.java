package com.roamly.clients.merchant;

import com.roamly.api.merchant.ShopTradeAvailability;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

/** trade读取merchant门店营业事实的固定签名客户端。 */
@FeignClient(name = "roamly-merchant", contextId = "shopTradeClient",
        url = "${ray.merchant.trade-url:}", configuration = ShopTradeClientConfiguration.class)
public interface ShopTradeClient {
    /** 读取历史订单关联门店，停用状态不隐藏展示摘要。 */
    @GetMapping("/internal/v1/shops/{shopId}/trade-summary")
    com.roamly.api.merchant.ShopOrderSummary orderSummary(
            @PathVariable("shopId") String shopId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @GetMapping("/internal/v1/shops/{shopId}/trade-availability")
    ShopTradeAvailability availability(
            @PathVariable("shopId") String shopId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
