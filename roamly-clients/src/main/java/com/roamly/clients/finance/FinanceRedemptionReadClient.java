package com.roamly.clients.finance;

import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialContextQuery;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

/** trade后续核销查询使用的finance只读契约，不具有任何资金写入能力。 */
@FeignClient(name = "roamly-finance",contextId = "financeRedemptionReadClient",
        url = "${ray.finance.redemption-read-url:}",configuration = FinanceRedemptionReadClientConfiguration.class)
public interface FinanceRedemptionReadClient {
    @PostMapping(value = "/internal/v1/redemptions/financial-contexts",consumes = "application/json")
    List<RedemptionFinancialContext> query(
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent,
            @RequestBody RedemptionFinancialContextQuery query);
}
