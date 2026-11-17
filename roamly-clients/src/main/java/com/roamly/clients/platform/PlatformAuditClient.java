package com.roamly.clients.platform;

import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.api.platform.AuditReceipt;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

/** 仅传输已完成业务的审计事实；不传播用户Bearer或全局事务，不自动重试。 */
@FeignClient(name="roamly-platform",contextId="platformAuditClient",configuration=PlatformAuditClientConfiguration.class)
public interface PlatformAuditClient {
    /** 调用者保持稳定幂等键与载荷，每次请求重新签名，失败由生产端持久化投递流程处理。 */
    @PostMapping(value="/internal/v1/audit-logs",consumes="application/json")
    AuditReceipt append(@RequestHeader("Idempotency-Key") String key,@RequestBody AuditAppendCommand command,
        @RequestHeader("X-Roamly-Request-Id") String requestId,@RequestHeader("traceparent") String traceparent);
}
