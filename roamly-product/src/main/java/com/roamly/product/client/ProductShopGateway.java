package com.roamly.product.client;

import com.roamly.product.exception.BusinessException;
import com.roamly.api.merchant.ShopProductSnapshot;
import com.roamly.api.merchant.ShopProductReviewSnapshot;
import com.roamly.clients.merchant.ShopProductClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collection;
import java.util.List;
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
        RequestContext context = context();
        try {
            return client.snapshot(shopId.toString(), context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            if (exception.status() == 404) {
                throw BusinessException.notFound("SHOP_NOT_FOUND", "商户不存在");
            }
            throw new BusinessException(503, "SHOP_SERVICE_UNAVAILABLE", "门店服务暂不可用");
        }
    }

    /** 一次读取当前审核页所需的门店和主账号快照，避免跨服务逐行查询。 */
    public List<ShopProductReviewSnapshot> reviewSnapshots(Collection<Long> shopIds) {
        if (shopIds.isEmpty()) return List.of();
        String values = shopIds.stream().distinct().limit(101)
                .map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        if (values.isBlank() || values.split(",").length > 100) {
            throw new IllegalArgumentException("At most 100 shop IDs are allowed");
        }
        RequestContext context = context();
        try {
            return List.copyOf(client.reviewSnapshots(
                    values, context.requestId(), context.traceparent()));
        } catch (FeignException exception) {
            throw new BusinessException(503, "SHOP_SERVICE_UNAVAILABLE", "门店服务暂不可用");
        } catch (RuntimeException exception) {
            throw new BusinessException(503, "SHOP_SERVICE_UNAVAILABLE", "门店服务暂不可用");
        }
    }

    private RequestContext context() {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        String traceparent = request.getHeader("traceparent");
        if (requestId == null || requestId.isBlank() || traceparent == null || traceparent.isBlank()) {
            throw new BusinessException(500, "INVALID_REQUEST_CONTEXT", "请求链路上下文缺失");
        }
        return new RequestContext(requestId, traceparent);
    }

    private record RequestContext(String requestId, String traceparent) {}
}
