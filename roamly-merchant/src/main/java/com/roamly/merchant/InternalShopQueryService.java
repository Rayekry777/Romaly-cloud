package com.roamly.merchant;

import com.ray.entity.Shop;
import com.ray.exception.BusinessException;
import com.ray.mapper.ShopMapper;
import com.ray.enums.ShopStatus;
import com.roamly.api.merchant.ShopContentAvailability;
import com.roamly.api.merchant.ShopContentSummary;
import com.roamly.api.merchant.ShopProductSnapshot;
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
        Long shopId = parseId(value);
        Shop shop = shops.selectById(shopId);
        if (shop == null) throw BusinessException.notFound("SHOP_NOT_FOUND", "门店不存在");
        return new ShopContentSummary(shop.getId().toString(), shop.getName(),
                shop.getTypeId() == null ? null : shop.getTypeId().toString(), firstImage(shop.getImages()),
                shop.getAddress(), shop.getScore() == null ? 0 : shop.getScore());
    }

    /** 仅在门店存在且处于营业状态时返回确认结果。 */
    public ShopContentAvailability contentAvailability(String value) {
        Long shopId = parseId(value);
        Shop shop = shops.selectById(shopId);
        if (shop == null || !ShopStatus.ACTIVE.name().equals(shop.getStatus())) {
            throw BusinessException.notFound("SHOP_NOT_FOUND", "商户不存在或已停用");
        }
        return new ShopContentAvailability(shopId.toString());
    }

    /** 返回product执行公开资格判断和详情展示所需的门店权威事实。 */
    public ShopProductSnapshot productSnapshot(String value) {
        Long shopId = parseId(value);
        Shop shop = shops.selectById(shopId);
        if (shop == null) throw BusinessException.notFound("SHOP_NOT_FOUND", "商户不存在");
        return new ShopProductSnapshot(shop.getId().toString(), shop.getName(),
                shop.getTypeId() == null ? null : shop.getTypeId().toString(), firstImage(shop.getImages()),
                shop.getAddress(), shop.getScore() == null ? 0 : shop.getScore(), shop.getStatus());
    }

    private Long parseId(String value) {
        try {
            long shopId = Long.parseLong(value);
            if (shopId <= 0) throw new NumberFormatException("non-positive");
            return shopId;
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ID", "门店ID格式错误");
        }
    }

    private String firstImage(String images) {
        if (!StringUtils.hasText(images)) return null;
        String first = images.split(",", 2)[0].trim();
        return first.isEmpty() ? null : first;
    }
}
