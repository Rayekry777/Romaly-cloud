package com.roamly.clients.platform;

import com.roamly.api.platform.PostMediaQuery;
import com.roamly.api.platform.PostMediaSummary;
import com.roamly.api.platform.PostMediaBindingCommand;
import com.roamly.api.platform.PostMediaBindingSnapshot;
import com.roamly.api.platform.PostMediaOperationCommand;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** content专用的platform动态媒体摘要客户端。 */
@FeignClient(name = "roamly-platform", contextId = "postMediaClient",
        url = "${ray.platform.post-media-url:}", configuration = PostMediaClientConfiguration.class)
public interface PostMediaClient {
    /** 按请求顺序读取动态展示所需的媒体元数据。 */
    @PostMapping(value = "/internal/v1/post-media/summaries", consumes = "application/json")
    List<PostMediaSummary> summaries(
            @RequestBody PostMediaQuery query,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/post-media/binding-preparations", consumes = "application/json")
    PostMediaBindingSnapshot prepare(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody PostMediaBindingCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/post-media/binding-commits", consumes = "application/json")
    PostMediaBindingSnapshot commit(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody PostMediaOperationCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/post-media/binding-rollbacks", consumes = "application/json")
    PostMediaBindingSnapshot rollback(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody PostMediaOperationCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/post-media/binding-snapshots", consumes = "application/json")
    PostMediaBindingSnapshot snapshot(
            @RequestBody PostMediaOperationCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
