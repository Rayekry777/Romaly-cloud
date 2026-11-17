package com.roamly.discovery.client;

import com.roamly.discovery.config.ProductDiscoverySnapshotConfiguration;

import com.roamly.api.discovery.DiscoveryProductSnapshot;
import com.roamly.api.discovery.DiscoverySnapshotPage;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

/** Product-owned keyset snapshot used by the restartable projection bootstrap. */
@FeignClient(name = "roamly-product", contextId = "discoveryProductSnapshot",
        url = "${ray.product.discovery-snapshot-url:}",
        configuration = ProductDiscoverySnapshotConfiguration.class)
public interface ProductDiscoverySnapshotClient {
    @GetMapping("/internal/v1/discovery/bootstrap/products")
    DiscoverySnapshotPage<DiscoveryProductSnapshot> products(@RequestParam("afterId") long afterId,
            @RequestParam("limit") int limit,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
