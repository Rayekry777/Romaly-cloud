package com.roamly.clients.identity;

import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.identity.ConsumerContentProfile;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

/** 消费者身份专用客户端；调用方凭据分别授权会话校验和最小摘要读取。 */
@FeignClient(name = "roamly-identity", contextId = "consumerIdentityClient",
        configuration = ConsumerIdentityClientConfiguration.class)
public interface ConsumerIdentityClient {
    @GetMapping("/internal/v1/consumers/session")
    ConsumerSummary session(
            @RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 读取无敏感字段的消费者摘要，不传播入口Bearer。 */
    @GetMapping("/internal/v1/consumers/{userId}")
    ConsumerSummary summary(
            @PathVariable("userId") String userId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 读取内容发布位置判断所需的最小资料，不传播外部Bearer。 */
    @GetMapping("/internal/v1/consumers/{userId}/content-profile")
    ConsumerContentProfile contentProfile(
            @PathVariable("userId") String userId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
