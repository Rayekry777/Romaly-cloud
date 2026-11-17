package com.roamly.clients.product;

import com.roamly.api.product.ProductShopApplicability;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

/** merchant只读取商品真实适用门店，不取得购买、库存或写命令权限。 */
@FeignClient(name = "roamly-product", contextId = "productShopApplicabilityClient",
        url = "${ray.product.shop-applicability-url:}", configuration = ProductShopApplicabilityClientConfiguration.class)
public interface ProductShopApplicabilityClient {
    /** 读取一个商品的真实门店关联，缺失商品由完整空关联回执表示。 */
    @GetMapping("/internal/v1/products/{productId}/applicable-shops")
    ProductShopApplicability read(@PathVariable("productId") String productId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
