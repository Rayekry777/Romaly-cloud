package com.roamly.discovery;

import com.roamly.api.merchant.DiscoveryCityReference;
import com.roamly.api.merchant.DiscoveryLocationReference;
import com.roamly.api.merchant.DiscoveryShopTypeReference;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

/** Reads only merchant-owned public reference facts; it never receives a caller credential. */
@FeignClient(name = "roamly-merchant", contextId = "discoveryMerchantReference",
        url = "${ray.merchant.discovery-reference-url:}",
        configuration = MerchantDiscoveryReferenceConfiguration.class)
public interface MerchantDiscoveryReferenceClient {
    @GetMapping("/internal/v1/discovery/cities")
    List<DiscoveryCityReference> cities(@RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @GetMapping("/internal/v1/discovery/shop-types")
    List<DiscoveryShopTypeReference> shopTypes(@RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @GetMapping("/internal/v1/discovery/location-context")
    DiscoveryLocationReference resolve(@RequestParam("longitude") Double longitude,
            @RequestParam("latitude") Double latitude,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
