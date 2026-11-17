package com.roamly.clients.trade;

import com.roamly.api.support.MerchantSupportRefundContextQuery;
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

    /** 按权威门店校验商户建单关联退款。 */
    @PostMapping("/internal/v1/support/merchant-refund-context")
    SupportRefundContext resolveMerchant(
            @RequestBody MerchantSupportRefundContextQuery query,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
