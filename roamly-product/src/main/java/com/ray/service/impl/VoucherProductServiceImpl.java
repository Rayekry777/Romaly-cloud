package com.ray.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ray.dto.BusinessDayHoursDTO;
import com.ray.entity.VoucherPackageItem;
import com.ray.entity.VoucherProduct;
import com.ray.entity.VoucherProductCashRule;
import com.ray.entity.VoucherProductDetail;
import com.ray.entity.VoucherProductDiscountRule;
import com.ray.entity.VoucherProductMultiUseRule;
import com.ray.entity.VoucherProductTag;
import com.ray.enums.VoucherProductType;
import com.ray.enums.VoucherReviewStatus;
import com.ray.enums.VoucherSaleStatus;
import com.ray.enums.VoucherValidityType;
import com.ray.exception.BusinessException;
import com.ray.mapper.VoucherPackageItemMapper;
import com.ray.mapper.VoucherProductCashRuleMapper;
import com.ray.mapper.VoucherProductDetailMapper;
import com.ray.mapper.VoucherProductDiscountRuleMapper;
import com.ray.mapper.VoucherProductMapper;
import com.ray.mapper.VoucherProductMultiUseRuleMapper;
import com.ray.mapper.VoucherProductTagMapper;
import com.ray.service.VoucherProductService;
import com.ray.utils.converter.VoucherProductPresentation;
import com.ray.vo.ShopSummaryVO;
import com.ray.vo.VoucherPackageItemVO;
import com.ray.vo.VoucherProductCashRuleVO;
import com.ray.vo.VoucherProductDetailVO;
import com.ray.vo.VoucherProductDiscountRuleVO;
import com.ray.vo.VoucherProductMultiUseRuleVO;
import com.ray.vo.VoucherProductSectionVO;
import com.ray.vo.VoucherProductTagVO;
import com.ray.vo.VoucherProductVO;
import com.roamly.api.merchant.ShopProductSnapshot;
import com.roamly.product.ProductShopGateway;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Implements monolith-compatible public product visibility and presentation. */
@Service
public class VoucherProductServiceImpl implements VoucherProductService {
    private static final TypeReference<List<BusinessDayHoursDTO>> RULES_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<LocalDate>> DATES_TYPE = new TypeReference<>() {};

    private final VoucherProductMapper products;
    private final VoucherPackageItemMapper items;
    private final VoucherProductDetailMapper details;
    private final VoucherProductTagMapper tags;
    private final VoucherProductCashRuleMapper cashRules;
    private final VoucherProductDiscountRuleMapper discountRules;
    private final VoucherProductMultiUseRuleMapper multiUseRules;
    private final ProductShopGateway shops;
    private final JsonMapper json;
    private final Clock clock;

    @Autowired
    public VoucherProductServiceImpl(VoucherProductMapper products, VoucherPackageItemMapper items,
            VoucherProductDetailMapper details, VoucherProductTagMapper tags,
            VoucherProductCashRuleMapper cashRules, VoucherProductDiscountRuleMapper discountRules,
            VoucherProductMultiUseRuleMapper multiUseRules, ProductShopGateway shops,
            JsonMapper json) {
        this(products, items, details, tags, cashRules, discountRules, multiUseRules,
                shops, json, Clock.systemDefaultZone());
    }

    VoucherProductServiceImpl(VoucherProductMapper products, VoucherPackageItemMapper items,
            VoucherProductDetailMapper details, VoucherProductTagMapper tags,
            VoucherProductCashRuleMapper cashRules, VoucherProductDiscountRuleMapper discountRules,
            VoucherProductMultiUseRuleMapper multiUseRules, ProductShopGateway shops,
            JsonMapper json, Clock clock) {
        this.products = products;
        this.items = items;
        this.details = details;
        this.tags = tags;
        this.cashRules = cashRules;
        this.discountRules = discountRules;
        this.multiUseRules = multiUseRules;
        this.shops = shops;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public List<VoucherProductVO> listByShop(Long shopId, String status) {
        ShopProductSnapshot shop = shops.snapshot(shopId);
        if (status != null && !status.isBlank() && !VoucherSaleStatus.ON_SALE.name().equals(status)) {
            throw BusinessException.badRequest("INVALID_STATUS", "公开接口仅支持查询 ON_SALE 商品");
        }
        if (!"ACTIVE".equals(shop.status())) return List.of();
        LocalDateTime now = LocalDateTime.now(clock);
        return products.selectList(new LambdaQueryWrapper<VoucherProduct>()
                        .eq(VoucherProduct::getShopId, shopId)
                        .eq(VoucherProduct::getReviewStatus, VoucherReviewStatus.APPROVED.name())
                        .orderByAsc(VoucherProduct::getId)).stream()
                .filter(product -> isOnSale(product, shop, now))
                .map(product -> toVO(product, shop, VoucherSaleStatus.ON_SALE)).toList();
    }

    @Override
    public VoucherProductDetailVO getDetail(Long productId) {
        VoucherProduct product = products.selectById(productId);
        if (product == null) throw productNotFound();
        ShopProductSnapshot shop;
        try {
            shop = shops.snapshot(product.getShopId());
        } catch (BusinessException exception) {
            if ("SHOP_NOT_FOUND".equals(exception.code())) throw productNotFound();
            throw exception;
        }
        if (!isOnSale(product, shop, LocalDateTime.now(clock))) throw productNotFound();
        return new VoucherProductDetailVO(toVO(product, shop, VoucherSaleStatus.ON_SALE), shopSummary(shop));
    }

    private VoucherProductVO toVO(VoucherProduct product, ShopProductSnapshot shop, VoucherSaleStatus sale) {
        VoucherProductType type = VoucherProductType.valueOf(product.getProductType());
        VoucherValidityType validity = product.getValidityType() == null
                ? null : VoucherValidityType.valueOf(product.getValidityType());
        List<VoucherPackageItemVO> itemValues = items.selectList(
                        new LambdaQueryWrapper<VoucherPackageItem>()
                                .eq(VoucherPackageItem::getProductId, product.getId())
                                .orderByAsc(VoucherPackageItem::getSortOrder, VoucherPackageItem::getId)).stream()
                .map(item -> new VoucherPackageItemVO(id(item.getId()), item.getName(), item.getQuantity(),
                        item.getUnit(), item.getUnitPriceAmount(), item.getSortOrder())).toList();
        List<VoucherProductSectionVO> detailValues = details.selectList(
                        new LambdaQueryWrapper<VoucherProductDetail>()
                                .eq(VoucherProductDetail::getProductId, product.getId())
                                .orderByAsc(VoucherProductDetail::getSortOrder, VoucherProductDetail::getId)).stream()
                .map(value -> new VoucherProductSectionVO(id(value.getId()), value.getSectionType(),
                        value.getTitle(), value.getContent(), value.getSortOrder())).toList();
        List<VoucherProductTagVO> tagValues = tags.selectList(
                        new LambdaQueryWrapper<VoucherProductTag>()
                                .eq(VoucherProductTag::getProductId, product.getId())
                                .orderByAsc(VoucherProductTag::getSortOrder, VoucherProductTag::getId)).stream()
                .map(value -> new VoucherProductTagVO(id(value.getId()), value.getText(),
                        value.getIconKey(), value.getColorToken(), value.getSortOrder())).toList();
        VoucherProductCashRule cash = cashRules.selectById(product.getId());
        VoucherProductDiscountRule discount = discountRules.selectById(product.getId());
        VoucherProductMultiUseRule multi = multiUseRules.selectById(product.getId());
        return new VoucherProductVO(id(product.getId()), id(product.getShopId()), product.getTitle(),
                product.getSubTitle(), publicCoverPath(product), product.getPriceAmount(), product.getMarketAmount(),
                product.getAvailableStock(), product.getSoldCount(), product.getPurchaseLimit(),
                product.getProductType(), sale.name(), product.getSaleBeginTime(), product.getSaleEndTime(),
                VoucherProductPresentation.validityText(product), VoucherProductPresentation.usageRules(product),
                type.label(), sale.label(), product.getFaceValueAmount(), product.getMinimumSpendAmount(),
                product.getTotalUseCount(), validity == null ? null : validity.label(),
                product.getValidBeginTime(), product.getValidEndTime(), product.getValidDays(),
                read(product.getUsageRulesJson(), RULES_TYPE), read(product.getExcludedDatesJson(), DATES_TYPE),
                product.getReservationRequired(), product.getReservationNotice(), product.getStackable(),
                product.getRefundAnytime(), product.getRefundExpired(), itemValues, detailValues, tagValues,
                cash == null ? null : new VoucherProductCashRuleVO(cash.getFaceValueAmount(),
                        cash.getMinimumSpendAmount(), cash.getDescription()),
                discount == null ? null : new VoucherProductDiscountRuleVO(discount.getDiscountText(),
                        discount.getApplicableScope(), discount.getUsagePeriodText(), discount.getDescription()),
                multi == null ? null : new VoucherProductMultiUseRuleVO(multi.getTotalUseCount(),
                        multi.getUseUnit(), multi.getDescription()), voucherLabel(type, product, discount));
    }

    private boolean isOnSale(VoucherProduct product, ShopProductSnapshot shop, LocalDateTime now) {
        return product != null && shop != null && "ACTIVE".equals(shop.status())
                && VoucherReviewStatus.APPROVED.name().equals(product.getReviewStatus())
                && VoucherSaleStatus.ON_SALE.name().equals(product.getSaleStatus())
                && product.getAvailableStock() != null && product.getAvailableStock() > 0
                && (product.getSaleBeginTime() == null || !now.isBefore(product.getSaleBeginTime()))
                && (product.getSaleEndTime() == null || !now.isAfter(product.getSaleEndTime()));
    }

    private ShopSummaryVO shopSummary(ShopProductSnapshot shop) {
        return new ShopSummaryVO(shop.id(), shop.name(), shop.typeId(), shop.cover(), shop.address(), shop.score());
    }

    private String publicCoverPath(VoucherProduct product) {
        return product.getCoverMediaId() == null ? null
                : "/v1/voucher-products/" + product.getId() + "/media/" + product.getCoverMediaId() + "/content";
    }

    private String voucherLabel(VoucherProductType type, VoucherProduct product,
            VoucherProductDiscountRule discount) {
        if (type == VoucherProductType.CASH && product.getFaceValueAmount() != null) {
            String amount = String.format(java.util.Locale.ROOT, "%.2f", product.getFaceValueAmount() / 100.0)
                    .replaceAll("\\.?0+$", "");
            return amount + "元代金券";
        }
        if (type == VoucherProductType.MULTI_USE && product.getTotalUseCount() != null) {
            return product.getTotalUseCount() + "次卡";
        }
        if (type == VoucherProductType.DISCOUNT) {
            String text = discount == null ? null : discount.getDiscountText();
            return text == null || text.isBlank() ? null : text.trim();
        }
        return null;
    }

    private <T> T read(String value, TypeReference<T> type) {
        try {
            return json.readValue(value == null || value.isBlank() ? "[]" : value, type);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("团购商品结构化字段损坏", exception);
        }
    }

    private String id(Long value) { return value == null ? null : value.toString(); }

    private BusinessException productNotFound() {
        return BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购商品不存在");
    }
}
