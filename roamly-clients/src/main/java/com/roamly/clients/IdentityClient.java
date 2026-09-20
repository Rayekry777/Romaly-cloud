package com.roamly.clients;

import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.identity.AdminAuthority;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

/** 消费者与管理员权威查询客户端；通过Nacos解析目标，失败不降级为有效身份。 */
@FeignClient(name="roamly-identity",contextId="identityClient",configuration=IdentityClientConfiguration.class)
public interface IdentityClient {
    /** 服务和用户权限同时校验；权限查询串由签名器绑定，失败不降级。 */
    @GetMapping("/internal/v1/admins/session")
    AdminAuthority adminSession(@RequestHeader("Authorization") String bearer,
        @RequestParam("permission") String permission,
        @RequestHeader("X-Roamly-Request-Id") String requestId,@RequestHeader("traceparent") String traceparent);

    /** 用户Bearer只用于消费者校验，服务签名由独立拦截器生成。 */
    @GetMapping("/internal/v1/consumers/session")
    ConsumerSummary session(@RequestHeader("Authorization") String bearer,
        @RequestHeader("X-Roamly-Request-Id") String requestId,@RequestHeader("traceparent") String traceparent);

    /** 读取无敏感字段的最小摘要；业务调用者仍负责自身资源权限。 */
    @GetMapping("/internal/v1/consumers/{userId}")
    ConsumerSummary summary(@PathVariable("userId") String userId,
        @RequestHeader("X-Roamly-Request-Id") String requestId,@RequestHeader("traceparent") String traceparent);
}
