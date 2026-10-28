package com.roamly.clients;

import com.roamly.api.support.SupportRefundContext;
import com.roamly.api.support.SupportRefundContextQuery;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** support查询finance消费者退款归属的最小内部客户端。 */
@FeignClient(name = "roamly-finance", contextId = "supportRefundContextClient",
        configuration = SupportRefundContextClientConfiguration.class)
public interface SupportRefundContextClient {
    @PostMapping("/internal/v1/support/consumer-refund-context")
    SupportRefundContext resolve(
            @RequestBody SupportRefundContextQuery query,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
