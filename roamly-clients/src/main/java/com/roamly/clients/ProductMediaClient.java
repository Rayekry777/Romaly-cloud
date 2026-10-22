package com.roamly.clients;

import com.roamly.api.platform.VoucherMediaQuery;
import com.roamly.api.platform.VoucherMediaSnapshot;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** product专用的platform券媒体内容客户端。 */
@FeignClient(name = "roamly-platform", contextId = "productMediaClient",
        url = "${ray.platform.product-media-url:}", configuration = ProductMediaClientConfiguration.class)
public interface ProductMediaClient {

    @PostMapping(value = "/internal/v1/business-media/voucher-products/{productId}/summaries",
            consumes = "application/json")
    VoucherMediaSnapshot summaries(
            @PathVariable("productId") String productId,
            @RequestBody VoucherMediaQuery query,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @GetMapping("/internal/v1/business-media/voucher-products/{productId}/media/{mediaId}/content")
    ResponseEntity<byte[]> content(
            @PathVariable("productId") String productId,
            @PathVariable("mediaId") String mediaId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
