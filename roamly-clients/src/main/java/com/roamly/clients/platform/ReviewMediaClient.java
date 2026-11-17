package com.roamly.clients.platform;

import com.roamly.api.platform.ReviewMediaBindingCommand;
import com.roamly.api.platform.ReviewMediaBindingSnapshot;
import com.roamly.api.platform.ReviewMediaOperationCommand;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** merchant点评专用platform媒体客户端，与入驻及头像凭据隔离。 */
@FeignClient(name = "roamly-platform", contextId = "reviewMediaClient",
        url = "${ray.platform.review-media-url:}", configuration = ReviewMediaClientConfiguration.class)
public interface ReviewMediaClient {
    @PostMapping(value = "/internal/v1/review-media/binding-preparations", consumes = "application/json")
    ReviewMediaBindingSnapshot prepare(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ReviewMediaBindingCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/review-media/binding-commits", consumes = "application/json")
    ReviewMediaBindingSnapshot commit(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ReviewMediaOperationCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/review-media/binding-rollbacks", consumes = "application/json")
    ReviewMediaBindingSnapshot rollback(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ReviewMediaOperationCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/review-media/binding-snapshots", consumes = "application/json")
    ReviewMediaBindingSnapshot snapshot(
            @RequestBody ReviewMediaOperationCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
