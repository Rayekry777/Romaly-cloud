package com.roamly.product.service;

import com.roamly.product.client.ProductMediaGateway;

import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherProductMapper;
import org.springframework.stereotype.Service;

/** 保持单体审核可见规则并将媒体归属与对象读取委托给platform。 */
@Service
public class VoucherProductMediaService {
    private final VoucherProductMapper products;
    private final ProductMediaGateway media;

    public VoucherProductMediaService(VoucherProductMapper products, ProductMediaGateway media) {
        this.products = products;
        this.media = media;
    }

    public ProductMediaGateway.ProductMediaContent content(Long productId, Long mediaId) {
        VoucherProduct product = products.selectById(productId);
        if (product == null || !"APPROVED".equals(product.getReviewStatus())) {
            throw BusinessException.notFound("VOUCHER_MEDIA_NOT_FOUND", "团购商品图片不存在");
        }
        return media.content(productId, mediaId);
    }
}
