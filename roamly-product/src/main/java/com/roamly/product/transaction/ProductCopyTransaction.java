package com.roamly.product.transaction;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.product.entity.VoucherPackageItem;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.entity.VoucherProductCashRule;
import com.roamly.product.entity.VoucherProductDetail;
import com.roamly.product.entity.VoucherProductDiscountRule;
import com.roamly.product.entity.VoucherProductMultiUseRule;
import com.roamly.product.entity.VoucherProductTag;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductCashRuleMapper;
import com.roamly.product.mapper.VoucherProductDetailMapper;
import com.roamly.product.mapper.VoucherProductDiscountRuleMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.product.mapper.VoucherProductMultiUseRuleMapper;
import com.roamly.product.mapper.VoucherProductTagMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.databind.json.JsonMapper;

/** 在product单库短事务内复制商品和六类子事实，并重置生命周期字段。 */
@Service
public class ProductCopyTransaction {
    private final VoucherProductMapper products;
    private final VoucherPackageItemMapper items;
    private final VoucherProductDetailMapper details;
    private final VoucherProductTagMapper tags;
    private final VoucherProductCashRuleMapper cashRules;
    private final VoucherProductDiscountRuleMapper discountRules;
    private final VoucherProductMultiUseRuleMapper multiUseRules;
    private final ProductAuditEventStore auditEvents;
    private final JsonMapper json;

    public ProductCopyTransaction(VoucherProductMapper products, VoucherPackageItemMapper items,
            VoucherProductDetailMapper details, VoucherProductTagMapper tags,
            VoucherProductCashRuleMapper cashRules, VoucherProductDiscountRuleMapper discountRules,
            VoucherProductMultiUseRuleMapper multiUseRules, ProductAuditEventStore auditEvents, JsonMapper json) {
        this.products = products; this.items = items; this.details = details; this.tags = tags;
        this.cashRules = cashRules; this.discountRules = discountRules; this.multiUseRules = multiUseRules;
        this.auditEvents = auditEvents; this.json = json;
    }

    /** 锁定源商品后一次性落入完整副本；方法内禁止远程调用。 */
    @Transactional
    public VoucherProduct copy(MerchantAuthority authority, long shopId, long sourceProductId,
            int sourceVersion, long targetProductId, Long coverMediaId, List<Long> detailMediaIds, String traceId) {
        VoucherProduct source = products.selectOne(new QueryWrapper<VoucherProduct>()
                .eq("id", sourceProductId).eq("shop_id", shopId).last("FOR UPDATE"));
        if (source == null) throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        if (!Integer.valueOf(sourceVersion).equals(source.getVersion())) {
            throw new BusinessException(409, "VOUCHER_PRODUCT_VERSION_CONFLICT", "源团购券已变化，请重新复制");
        }
        VoucherProduct target = draft(source, targetProductId, coverMediaId, detailMediaIds);
        if (products.insert(target) != 1) throw new IllegalStateException("团购券副本创建失败");
        copyItems(sourceProductId, targetProductId);
        copyDetails(sourceProductId, targetProductId);
        copyTags(sourceProductId, targetProductId);
        copyRules(sourceProductId, targetProductId);
        auditEvents.appendDraftCopied(authority, target, sourceProductId, traceId);
        return target;
    }

    private VoucherProduct draft(VoucherProduct source, long targetId, Long coverId, List<Long> detailIds) {
        return new VoucherProduct().setId(targetId).setShopId(source.getShopId())
                .setProductType(source.getProductType()).setTitle(copyTitle(source.getTitle()))
                .setSubTitle(source.getSubTitle()).setCoverMediaId(coverId)
                .setDetailMediaIdsJson(json.writeValueAsString(detailIds))
                .setPriceAmount(source.getPriceAmount()).setMarketAmount(source.getMarketAmount())
                .setMerchantSubsidyAmount(source.getMerchantSubsidyAmount()).setPlatformDiscountAmount(0L)
                .setFaceValueAmount(source.getFaceValueAmount()).setMinimumSpendAmount(source.getMinimumSpendAmount())
                .setTotalUseCount(source.getTotalUseCount()).setTotalStock(source.getTotalStock())
                .setAvailableStock(source.getTotalStock()).setSoldCount(0).setPurchaseLimit(source.getPurchaseLimit())
                .setSaleBeginTime(source.getSaleBeginTime()).setSaleEndTime(source.getSaleEndTime())
                .setValidityType(source.getValidityType()).setValidBeginTime(source.getValidBeginTime())
                .setValidEndTime(source.getValidEndTime()).setValidDays(source.getValidDays())
                .setUsageRulesJson(source.getUsageRulesJson()).setExcludedDatesJson(source.getExcludedDatesJson())
                .setReservationRequired(source.getReservationRequired()).setReservationNotice(source.getReservationNotice())
                .setStackable(source.getStackable()).setRefundAnytime(source.getRefundAnytime())
                .setRefundExpired(source.getRefundExpired()).setReviewStatus(VoucherReviewStatus.DRAFT.name())
                .setVersion(0);
    }

    private String copyTitle(String title) {
        if (!StringUtils.hasText(title)) return null;
        String suffix = "（副本）";
        String value = title.trim();
        return value.length() + suffix.length() <= 120 ? value + suffix
                : value.substring(0, 120 - suffix.length()) + suffix;
    }

    private void copyItems(long source, long target) {
        for (VoucherPackageItem value : items.selectList(new QueryWrapper<VoucherPackageItem>()
                .eq("product_id", source).orderByAsc("sort_order", "id"))) {
            if (items.insert(new VoucherPackageItem().setProductId(target).setName(value.getName())
                    .setQuantity(value.getQuantity()).setUnit(value.getUnit())
                    .setUnitPriceAmount(value.getUnitPriceAmount()).setSortOrder(value.getSortOrder())) != 1) {
                throw new IllegalStateException("团购券副本明细保存失败");
            }
        }
    }

    private void copyDetails(long source, long target) {
        for (VoucherProductDetail value : details.selectList(new QueryWrapper<VoucherProductDetail>()
                .eq("product_id", source).orderByAsc("sort_order", "id"))) {
            requireInserted(details.insert(new VoucherProductDetail().setProductId(target)
                    .setSectionType(value.getSectionType()).setTitle(value.getTitle())
                    .setContent(value.getContent()).setSortOrder(value.getSortOrder())));
        }
    }

    private void copyTags(long source, long target) {
        for (VoucherProductTag value : tags.selectList(new QueryWrapper<VoucherProductTag>()
                .eq("product_id", source).orderByAsc("sort_order", "id"))) {
            requireInserted(tags.insert(new VoucherProductTag().setProductId(target).setText(value.getText())
                    .setIconKey(value.getIconKey()).setColorToken(value.getColorToken())
                    .setSortOrder(value.getSortOrder())));
        }
    }

    private void copyRules(long source, long target) {
        VoucherProductCashRule cash = cashRules.selectById(source);
        if (cash != null) requireInserted(cashRules.insert(new VoucherProductCashRule().setProductId(target)
                .setFaceValueAmount(cash.getFaceValueAmount()).setMinimumSpendAmount(cash.getMinimumSpendAmount())
                .setDescription(cash.getDescription())));
        VoucherProductDiscountRule discount = discountRules.selectById(source);
        if (discount != null) requireInserted(discountRules.insert(new VoucherProductDiscountRule().setProductId(target)
                .setDiscountText(discount.getDiscountText()).setApplicableScope(discount.getApplicableScope())
                .setUsagePeriodText(discount.getUsagePeriodText()).setDescription(discount.getDescription())));
        VoucherProductMultiUseRule multi = multiUseRules.selectById(source);
        if (multi != null) requireInserted(multiUseRules.insert(new VoucherProductMultiUseRule().setProductId(target)
                .setTotalUseCount(multi.getTotalUseCount()).setUseUnit(multi.getUseUnit())
                .setDescription(multi.getDescription())));
    }

    private void requireInserted(int affected) {
        if (affected != 1) throw new IllegalStateException("团购券副本结构化事实保存失败");
    }
}
