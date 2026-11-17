package com.roamly.clients.merchant;

import com.roamly.api.merchant.ShopContentSummary;
import com.roamly.api.merchant.ShopContentAvailability;
import com.roamly.api.merchant.PostPlacementSnapshot;
import com.roamly.api.merchant.CityContentSnapshot;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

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

    /** 校验门店存在且处于营业状态，供门店动态列表执行权威判断。 */
    @GetMapping("/internal/v1/shops/{shopId}/content-availability")
    ShopContentAvailability availability(
            @PathVariable("shopId") String shopId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 由merchant权威解析普通动态或探店动态的地域快照。 */
    @GetMapping("/internal/v1/content/post-placement")
    PostPlacementSnapshot placement(
            @RequestParam("shopVisit") boolean shopVisit,
            @RequestParam(value = "userCityCode", required = false) String userCityCode,
            @RequestParam(value = "shopId", required = false) String shopId,
            @RequestParam(value = "longitude", required = false) Double longitude,
            @RequestParam(value = "latitude", required = false) Double latitude,
            @RequestParam(value = "locationLabel", required = false) String locationLabel,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 校验列表筛选城市存在且启用。 */
    @GetMapping("/internal/v1/cities/{cityCode}/content-availability")
    CityContentSnapshot city(
            @PathVariable("cityCode") String cityCode,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
