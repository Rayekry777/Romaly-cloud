package com.roamly.clients.platform;

import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.api.platform.MerchantAvatarBindingCommand;
import com.roamly.api.platform.MerchantAvatarBindingSnapshot;
import org.springframework.http.ResponseEntity;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** merchant调用platform经营媒体权威命令的最小客户端，不传播用户Token。 */
@FeignClient(name = "roamly-platform", contextId = "platformMediaClient",
        url = "${ray.platform.media-url:}", configuration = PlatformMediaClientConfiguration.class)
public interface PlatformMediaClient {
    @PostMapping(value = "/internal/v1/business-media/application-draft-renewals", consumes = "application/json")
    ApplicationMediaSnapshot validateAndRenew(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ApplicationMediaCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/business-media/application-bindings", consumes = "application/json")
    ApplicationMediaSnapshot bind(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ApplicationMediaCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @PostMapping(value = "/internal/v1/business-media/application-snapshots", consumes = "application/json")
    ApplicationMediaSnapshot snapshot(
            @RequestBody ApplicationMediaCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 准备绑定商户新头像，不释放旧头像。 */
    @PostMapping(value = "/internal/v1/business-media/merchant-avatar-bindings", consumes = "application/json")
    MerchantAvatarBindingSnapshot prepareMerchantAvatar(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody MerchantAvatarBindingCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** merchant本地提交后释放旧头像。 */
    @PostMapping(value = "/internal/v1/business-media/merchant-avatar-releases", consumes = "application/json")
    MerchantAvatarBindingSnapshot releasePreviousMerchantAvatar(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody MerchantAvatarBindingCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 读取指定申请实际绑定的私有媒体，不接受外部Bearer。 */
    @GetMapping("/internal/v1/business-media/applications/{applicationId}/media/{mediaId}/content")
    ResponseEntity<byte[]> applicationContent(
            @PathVariable("applicationId") String applicationId,
            @PathVariable("mediaId") String mediaId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
