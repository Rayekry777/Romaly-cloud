package com.roamly.product;

import com.ray.exception.BusinessException;
import com.roamly.api.merchant.ShopProductSnapshot;
import com.roamly.clients.ShopProductClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/** Reads the merchant-owned shop facts required by product commands and queries. */
@Component
public class ProductShopGateway {
    private final ShopProductClient client;
    private final HttpServletRequest request;

    public ProductShopGateway(ShopProductClient client, HttpServletRequest request) {
        this.client = client;
        this.request = request;
    }

    /** Reads a shop snapshot without passing the external bearer token downstream. */
    public ShopProductSnapshot snapshot(Long shopId) {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        String traceparent = request.getHeader("traceparent");
        if (requestId == null || requestId.isBlank() || traceparent == null || traceparent.isBlank()) {
            throw new BusinessException(500, "INVALID_REQUEST_CONTEXT", "请求链路上下文缺失");
        }
        try {
            return client.snapshot(shopId.toString(), requestId, traceparent);
        } catch (FeignException exception) {
            if (exception.status() == 404) {
                throw BusinessException.notFound("SHOP_NOT_FOUND", "商户不存在");
            }
            throw new BusinessException(503, "SHOP_SERVICE_UNAVAILABLE", "门店服务暂不可用");
        }
    }
}
