package com.roamly.clients.platform;

import com.roamly.api.platform.UserAvatarBindingCommand;
import com.roamly.api.platform.UserAvatarBindingSnapshot;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

/** identity专用消费者头像协议，不承接其他媒体用途。 */
@FeignClient(name="roamly-platform",contextId="userAvatarMediaClient",url="${ray.platform.user-avatar-url:}",configuration=UserAvatarMediaClientConfiguration.class)
public interface UserAvatarMediaClient {
    /** 准备唯一头像操作。 */
    @PostMapping("/internal/v1/user-avatar-media/binding-preparations")
    UserAvatarBindingSnapshot prepare(@RequestBody UserAvatarBindingCommand command,@RequestHeader("Idempotency-Key") String key,
            @RequestHeader("X-Roamly-Request-Id") String requestId,@RequestHeader("traceparent") String trace);
    /** 确认已提交引用的头像操作。 */
    @PostMapping("/internal/v1/user-avatar-media/binding-commits")
    UserAvatarBindingSnapshot commit(@RequestBody UserAvatarBindingCommand command,@RequestHeader("Idempotency-Key") String key,
            @RequestHeader("X-Roamly-Request-Id") String requestId,@RequestHeader("traceparent") String trace);
    /** 取消未提交引用的操作，未知操作也记录取消墓碑。 */
    @PostMapping("/internal/v1/user-avatar-media/binding-rollbacks")
    UserAvatarBindingSnapshot rollback(@RequestBody UserAvatarBindingCommand command,@RequestHeader("Idempotency-Key") String key,
            @RequestHeader("X-Roamly-Request-Id") String requestId,@RequestHeader("traceparent") String trace);
    /** 查询指定操作权威事实。 */
    @PostMapping("/internal/v1/user-avatar-media/binding-snapshots")
    UserAvatarBindingSnapshot snapshot(@RequestBody UserAvatarBindingCommand command,
            @RequestHeader("X-Roamly-Request-Id") String requestId,@RequestHeader("traceparent") String trace);
}
