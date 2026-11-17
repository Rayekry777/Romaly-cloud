package com.roamly.clients.content;

import com.roamly.api.content.UserProfileCounts;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

/** identity专用最小只读能力，不承接外部Token或事务。 */
@FeignClient(name = "roamly-content", contextId = "contentUserProfileClient",
        url = "${ray.content.profile-counts-url:}", configuration = ContentUserProfileClientConfiguration.class)
public interface ContentUserProfileClient {
    /** 返回服务所有者的当前权威事实。 */
    @GetMapping("/internal/v1/users/{userId}/profile-counts")
    UserProfileCounts read(@PathVariable("userId") String userId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
