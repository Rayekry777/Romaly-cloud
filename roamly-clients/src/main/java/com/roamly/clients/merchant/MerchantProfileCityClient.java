package com.roamly.clients.merchant;

import com.roamly.api.merchant.EnabledCitySnapshot;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

/** identity专用最小只读能力，不承接外部Token或事务。 */
@FeignClient(name = "roamly-merchant", contextId = "merchantProfileCityClient",
        url = "${ray.merchant.profile-city-url:}", configuration = MerchantProfileCityClientConfiguration.class)
public interface MerchantProfileCityClient {
    /** 返回服务所有者的当前权威事实。 */
    @GetMapping("/internal/v1/cities/{cityCode}/profile-availability")
    EnabledCitySnapshot read(@PathVariable("cityCode") String cityCode,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
