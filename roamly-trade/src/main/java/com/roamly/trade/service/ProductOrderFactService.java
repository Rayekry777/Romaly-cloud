package com.roamly.trade.service;

import com.roamly.trade.mapper.ProductOrderFactMapper;

import com.roamly.api.trade.ProductOrderExistence;
import org.springframework.stereotype.Service;

/** 提供商品删除前所需的最小订单权威事实。 */
@Service
public class ProductOrderFactService {
    private final ProductOrderFactMapper orders;

    public ProductOrderFactService(ProductOrderFactMapper orders) {
        this.orders = orders;
    }

    /** 查询商品是否已产生订单，不泄露订单数量或内容。 */
    public ProductOrderExistence query(Long productId) {
        return new ProductOrderExistence(productId.toString(), orders.existsByProductId(productId));
    }
}
