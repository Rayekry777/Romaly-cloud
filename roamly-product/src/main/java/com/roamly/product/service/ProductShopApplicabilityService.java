package com.roamly.product.service;

import com.roamly.api.product.ProductShopApplicability;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 从product本库读取与单体EXISTS一致的商品门店关联，不附加商品状态筛选。 */
@Service
public class ProductShopApplicabilityService {
    private final JdbcTemplate jdbc;
    public ProductShopApplicabilityService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 商品不存在返回空门店，不按审核、上下架、库存或日期改变关联。 */
    public ProductShopApplicability read(Long productId) {
        List<String> shops = jdbc.query("SELECT shop_id FROM voucher_product WHERE id=?",
                (row, index) -> row.getString("shop_id"), productId);
        return new ProductShopApplicability(productId.toString(), shops.isEmpty() ? null : shops.getFirst());
    }
}
