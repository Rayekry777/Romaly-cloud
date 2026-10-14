package com.roamly.clients;

import com.roamly.api.merchant.MerchantAuthority;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

/** 商户权威会话客户端；通过Nacos解析，失败不能降级为有效商户。 */
@FeignClient(name = "roamly-merchant", contextId = "merchantClient", configuration = MerchantClientConfiguration.class)
public interface MerchantClient {
    @GetMapping("/internal/v1/merchants/session")
    MerchantAuthority session(
            @RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
