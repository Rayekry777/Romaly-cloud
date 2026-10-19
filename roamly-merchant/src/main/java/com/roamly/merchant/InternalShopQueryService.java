package com.roamly.merchant;

import com.ray.entity.Shop;
import com.ray.exception.BusinessException;
import com.ray.mapper.ShopMapper;
import com.roamly.api.merchant.ShopContentSummary;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** 从merchant权威门店表构造content所需的最小只读摘要。 */
@Service
public class InternalShopQueryService {
    private final ShopMapper shops;

    public InternalShopQueryService(ShopMapper shops) {
        this.shops = shops;
    }

    /** 按ID读取门店，不按营业状态过滤以保持单体动态详情语义。 */
    public ShopContentSummary contentSummary(String value) {
        Long shopId;
        try {
            shopId = Long.parseLong(value);
            if (shopId <= 0) throw new NumberFormatException("non-positive");
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ID", "门店ID格式错误");
        }
        Shop shop = shops.selectById(shopId);
        if (shop == null) throw BusinessException.notFound("SHOP_NOT_FOUND", "门店不存在");
        return new ShopContentSummary(shop.getId().toString(), shop.getName(),
                shop.getTypeId() == null ? null : shop.getTypeId().toString(), firstImage(shop.getImages()),
                shop.getAddress(), shop.getScore() == null ? 0 : shop.getScore());
    }

    private String firstImage(String images) {
        if (!StringUtils.hasText(images)) return null;
        String first = images.split(",", 2)[0].trim();
        return first.isEmpty() ? null : first;
    }
}
