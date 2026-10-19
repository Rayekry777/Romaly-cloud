package com.roamly.clients;

import com.roamly.api.merchant.ShopContentSummary;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

/** content专用的merchant门店展示摘要客户端。 */
@FeignClient(name = "roamly-merchant", contextId = "shopContentClient",
        url = "${ray.merchant.shop-content-url:}", configuration = ShopContentClientConfiguration.class)
public interface ShopContentClient {
    /** 读取动态详情所需的门店权威字段，不按营业状态过滤。 */
    @GetMapping("/internal/v1/shops/{shopId}/content-summary")
    ShopContentSummary summary(
            @PathVariable("shopId") String shopId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
