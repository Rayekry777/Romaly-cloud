package com.roamly.clients.trade;

import com.roamly.api.trade.MerchantDailyRedemptionSummary;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

/** finance只读获取trade按门店自然日聚合的核销快照。 */
@FeignClient(name = "roamly-trade", contextId = "tradeFinanceClient",
        url = "${ray.trade.finance-url:}", configuration = TradeFinanceClientConfiguration.class)
public interface TradeFinanceClient {
    /** 查询一个权威门店在指定北京时间自然日的核销汇总。 */
    @GetMapping("/internal/v1/finance/shops/{shopId}/days/{date}/redemptions")
    MerchantDailyRedemptionSummary dailyRedemptions(
            @PathVariable("shopId") String shopId,
            @PathVariable("date") String date,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
