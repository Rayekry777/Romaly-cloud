package com.roamly.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.merchant.enums.ShopStatus;
import com.roamly.api.merchant.ShopContentAvailability;
import com.roamly.api.merchant.ShopContentSummary;
import com.roamly.api.merchant.ShopProductSnapshot;
import com.roamly.api.merchant.ShopProductReviewSnapshot;
import com.roamly.api.merchant.ShopTradeAvailability;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** 从merchant权威门店表构造内容、商品和交易需要的最小只读摘要。 */
@Service
public class InternalShopQueryService {
    private final ShopMapper shops;
    private final MerchantAccountMapper accounts;

    public InternalShopQueryService(ShopMapper shops, MerchantAccountMapper accounts) {
        this.shops = shops;
        this.accounts = accounts;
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

    /** 仅在门店存在且营业时返回trade所需的最小确认。 */
    public ShopTradeAvailability tradeAvailability(String value) {
        Long shopId = parseId(value);
        Shop shop = shops.selectById(shopId);
        if (shop == null || !ShopStatus.ACTIVE.name().equals(shop.getStatus())) {
            throw BusinessException.notFound("SHOP_NOT_FOUND", "商户不存在或已停用");
        }
        return new ShopTradeAvailability(shopId.toString());
    }

    /** 读取订单当前门店摘要，首图保留原始空白且逗号空集合不越界。 */
    public com.roamly.api.merchant.ShopOrderSummary tradeSummary(String value) {
        Shop shop = shops.selectById(parseId(value));
        if (shop == null) throw BusinessException.notFound("SHOP_NOT_FOUND", "门店不存在");
        return new com.roamly.api.merchant.ShopOrderSummary(shop.getId().toString(), shop.getName(),
                shop.getTypeId() == null ? null : shop.getTypeId().toString(),
                shop.getImages() == null ? null : shop.getImages().split(",", -1)[0],
                shop.getAddress(), shop.getScore() == null ? 0 : shop.getScore());
    }

    /** 批量返回审核展示所需门店字段，并只关联每店TENANT主账号。 */
    public List<ShopProductReviewSnapshot> productReviewSnapshots(String value) {
        if (!StringUtils.hasText(value)) {
            throw BusinessException.badRequest("INVALID_SHOP_IDS", "shopIds不能为空");
        }
        String[] rawIds = value.split(",", -1);
        if (rawIds.length > 100) {
            throw BusinessException.badRequest("INVALID_SHOP_IDS", "shopIds数量必须在1至100之间");
        }
        LinkedHashSet<Long> ids = Arrays.stream(rawIds)
                .map(this::parseId).collect(Collectors.toCollection(LinkedHashSet::new));
        if (ids.isEmpty() || ids.size() > 100) {
            throw BusinessException.badRequest("INVALID_SHOP_IDS", "shopIds数量必须在1至100之间");
        }
        Map<Long, MerchantAccount> tenants = accounts.selectList(
                new QueryWrapper<MerchantAccount>().in("shop_id", ids).eq("role", "TENANT")
                        .orderByAsc("id")).stream()
                .collect(Collectors.toMap(MerchantAccount::getShopId, Function.identity(),
                        (first, ignored) -> first));
        return shops.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Shop::getId, Function.identity()))
                .entrySet().stream().filter(entry -> ids.contains(entry.getKey()))
                .sorted(java.util.Comparator.comparingInt(entry -> indexOf(ids, entry.getKey())))
                .map(entry -> reviewSnapshot(entry.getValue(), tenants.get(entry.getKey()))).toList();
    }

    private ShopProductReviewSnapshot reviewSnapshot(Shop shop, MerchantAccount tenant) {
        return new ShopProductReviewSnapshot(shop.getId().toString(), shop.getName(),
                shop.getTypeId() == null ? null : shop.getTypeId().toString(), firstImage(shop.getImages()),
                shop.getAddress(), shop.getScore() == null ? 0 : shop.getScore(), shop.getStatus(),
                tenant == null ? null : tenant.getId().toString(), tenant == null ? null : tenant.getNickname());
    }

    private int indexOf(LinkedHashSet<Long> ids, Long target) {
        int index = 0;
        for (Long id : ids) {
            if (id.equals(target)) return index;
            index++;
        }
        return Integer.MAX_VALUE;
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
