package com.roamly.clients;

import com.roamly.api.identity.ConsumerSummary;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

/** platform专用消费者会话客户端，使用独立最小权限服务身份。 */
@FeignClient(name = "roamly-identity", contextId = "consumerIdentityClient",
        configuration = ConsumerIdentityClientConfiguration.class)
public interface ConsumerIdentityClient {
    @GetMapping("/internal/v1/consumers/session")
    ConsumerSummary session(
            @RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
