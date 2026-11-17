package com.roamly.clients.platform;

import com.roamly.api.platform.SupportMediaContentSnapshot;
import com.roamly.api.platform.SupportMediaDeleteReceipt;
import com.roamly.api.platform.SupportMediaObjectCommand;
import com.roamly.api.platform.SupportMediaObjectSnapshot;
import com.roamly.api.platform.SupportMediaUploadCommand;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** support专用的platform客服私有对象客户端，不传播外部Bearer。 */
@FeignClient(name = "roamly-platform", contextId = "supportMediaClient",
        url = "${ray.platform.support-media-url:}",
        configuration = SupportMediaClientConfiguration.class)
public interface SupportMediaClient {
    @PostMapping(value = "/internal/v1/support-media/uploads", consumes = "application/json")
    SupportMediaObjectSnapshot upload(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody SupportMediaUploadCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/support-media/contents", consumes = "application/json")
    SupportMediaContentSnapshot content(
            @RequestBody SupportMediaObjectCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/support-media/deletions", consumes = "application/json")
    SupportMediaDeleteReceipt delete(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody SupportMediaObjectCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
