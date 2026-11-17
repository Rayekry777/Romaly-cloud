package com.roamly.clients.trade;

import com.roamly.api.support.MerchantSupportTradeContextQuery;
import com.roamly.api.support.SupportTradeContext;
import com.roamly.api.support.SupportTradeContextQuery;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

/** support查询trade消费者关联资源归属的最小内部客户端。 */
@FeignClient(name = "roamly-trade", contextId = "supportTradeContextClient",
        configuration = SupportTradeContextClientConfiguration.class)
public interface SupportTradeContextClient {
    @PostMapping("/internal/v1/support/consumer-trade-context")
    SupportTradeContext resolve(
            @RequestBody SupportTradeContextQuery query,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 按权威门店校验商户建单关联交易资源。 */
    @PostMapping("/internal/v1/support/merchant-trade-context")
    SupportTradeContext resolveMerchant(
            @RequestBody MerchantSupportTradeContextQuery query,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
