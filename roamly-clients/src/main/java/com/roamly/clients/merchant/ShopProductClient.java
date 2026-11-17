package com.roamly.clients.merchant;

import com.roamly.api.merchant.ShopProductSnapshot;
import com.roamly.api.merchant.ShopProductReviewSnapshot;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

/** product专用的merchant门店权威快照客户端。 */
@FeignClient(name = "roamly-merchant", contextId = "shopProductClient",
        url = "${ray.merchant.shop-product-url:}", configuration = ShopProductClientConfiguration.class)
public interface ShopProductClient {
    /** 查询商品公开资格和详情展示所需的最小门店事实。 */
    @GetMapping("/internal/v1/shops/{shopId}/product-snapshot")
    ShopProductSnapshot snapshot(
            @PathVariable("shopId") String shopId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 批量查询管理端审核列表与详情所需的门店和主账号字段。 */
    @GetMapping("/internal/v1/shops/product-review-snapshots")
    List<ShopProductReviewSnapshot> reviewSnapshots(
            @RequestParam("shopIds") String shopIds,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
