package com.roamly.clients.platform;

import com.roamly.api.platform.VoucherMediaQuery;
import com.roamly.api.platform.VoucherMediaSnapshot;
import com.roamly.api.platform.VoucherMediaBindingCommand;
import com.roamly.api.platform.VoucherMediaBindingSnapshot;
import com.roamly.api.platform.VoucherMediaOperationCommand;
import com.roamly.api.platform.VoucherMediaCopyCommand;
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

    @PostMapping(value = "/internal/v1/voucher-media/copies", consumes = "application/json")
    VoucherMediaBindingSnapshot copy(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody VoucherMediaCopyCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/voucher-media/binding-preparations", consumes = "application/json")
    VoucherMediaBindingSnapshot prepare(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody VoucherMediaBindingCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/voucher-media/binding-commits", consumes = "application/json")
    VoucherMediaBindingSnapshot commit(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody VoucherMediaOperationCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/voucher-media/binding-rollbacks", consumes = "application/json")
    VoucherMediaBindingSnapshot rollback(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody VoucherMediaOperationCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/voucher-media/binding-snapshots", consumes = "application/json")
    VoucherMediaBindingSnapshot bindingSnapshot(
            @RequestBody VoucherMediaOperationCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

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
