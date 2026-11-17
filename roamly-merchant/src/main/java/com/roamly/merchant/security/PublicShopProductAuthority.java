package com.roamly.merchant.security;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.clients.product.ProductShopApplicabilityClient;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;

/** 商品关联只接受同步权威结果，超时或不可信响应不降级成空列表。 */
@Service
public class PublicShopProductAuthority {
    private final ProductShopApplicabilityClient client;
    private final HttpServletRequest request;

    public PublicShopProductAuthority(ProductShopApplicabilityClient client, HttpServletRequest request) {
        this.client = client; this.request = request;
    }

    /** 返回商品真实适用门店；商品缺失或未关联门店返回空。 */
    public Long shopOf(Long productId) {
        try {
            var context = AdminAuthorityService.context(request);
            var response = client.read(productId.toString(), context.requestId(), context.traceparent());
            if (response == null || !productId.toString().equals(response.productId())) throw unavailable();
            if (response.shopId() == null) return null;
            long id = Long.parseLong(response.shopId());
            if (id <= 0 || !Long.toString(id).equals(response.shopId())) throw unavailable();
            return id;
        } catch (RuntimeException exception) {
            throw unavailable();
        }
    }

    private static BusinessException unavailable() {
        return new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
    }
}
