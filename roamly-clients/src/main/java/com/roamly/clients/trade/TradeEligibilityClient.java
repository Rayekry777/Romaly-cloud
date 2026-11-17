package com.roamly.clients.trade;

import com.roamly.api.trade.ConsumptionEligibility;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

/** merchant点评只读trade消费资格，不获得订单或用户券实体。 */
@FeignClient(name = "roamly-trade", contextId = "tradeEligibilityClient",
        url = "${ray.trade.eligibility-url:}", configuration = TradeEligibilityClientConfiguration.class)
public interface TradeEligibilityClient {
    @GetMapping("/internal/v1/consumption-eligibility/users/{userId}/shops/{shopId}")
    ConsumptionEligibility query(
            @PathVariable("userId") String userId,
            @PathVariable("shopId") String shopId,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
