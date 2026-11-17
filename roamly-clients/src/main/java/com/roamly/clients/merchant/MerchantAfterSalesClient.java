package com.roamly.clients.merchant;

import com.roamly.api.merchant.MerchantAuthority;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

/** finance访问merchant售后经营门禁与精确权限的固定签名客户端。 */
@FeignClient(name = "roamly-merchant", contextId = "merchantAfterSalesClient",
        configuration = MerchantAfterSalesClientConfiguration.class)
public interface MerchantAfterSalesClient {
    /** 参数绑定前只校验会话和经营状态，不提前判断具体角色权限。 */
    @GetMapping("/internal/v1/merchants/after-sales-access")
    MerchantAuthority access(@RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 校验AFTER_SALES_READ并返回当前门店范围。 */
    @GetMapping("/internal/v1/merchants/after-sales-reader")
    MerchantAuthority reader(@RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);

    /** 校验AFTER_SALES_CREATE并返回当前门店范围。 */
    @GetMapping("/internal/v1/merchants/after-sales-creator")
    MerchantAuthority creator(@RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Roamly-Request-Id") String requestId,
            @RequestHeader("traceparent") String traceparent);
}
