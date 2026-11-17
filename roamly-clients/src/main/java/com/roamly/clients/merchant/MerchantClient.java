package com.roamly.clients.merchant;

import com.roamly.api.merchant.MerchantAuthority;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

/** 商户权威会话客户端；通过Nacos解析，失败不能降级为有效商户。 */
@FeignClient(name = "roamly-merchant", contextId = "merchantClient", configuration = MerchantClientConfiguration.class)
public interface MerchantClient {
    /** 由merchant验证核销查询经营资格，不额外要求订单或财务权限。 */
    @GetMapping("/internal/v1/merchants/redemption-reader")
    MerchantAuthority redemptionReader(
            @RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 由merchant执行经营门禁、会话注销和ORDER_READ，调用方不传入门店ID。 */
    @GetMapping("/internal/v1/merchants/order-reader")
    MerchantAuthority orderReader(
            @RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    @GetMapping("/internal/v1/merchants/session")
    MerchantAuthority session(
            @RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
