package com.roamly.product.transaction;

import com.roamly.product.dto.ProductDraftSnapshot;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.roamly.product.dto.MerchantVoucherPackageItemDTO;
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
import com.roamly.product.repository.ProductMediaChangeStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 在product单库短事务内覆盖商品事实、结构化明细、审计Outbox和媒体恢复凭据。 */
@Service
public class ProductDraftUpdateTransaction {
    private final VoucherProductMapper products;
    private final VoucherPackageItemMapper items;
    private final VoucherProductDetailMapper details;
    private final VoucherProductTagMapper tags;
    private final VoucherProductCashRuleMapper cashRules;
    private final VoucherProductDiscountRuleMapper discountRules;
    private final VoucherProductMultiUseRuleMapper multiUseRules;
    private final ProductAuditEventStore auditEvents;
    private final ProductMediaChangeStore mediaChanges;
    private final JsonMapper json;

    public ProductDraftUpdateTransaction(VoucherProductMapper products, VoucherPackageItemMapper items,
            VoucherProductDetailMapper details, VoucherProductTagMapper tags,
            VoucherProductCashRuleMapper cashRules, VoucherProductDiscountRuleMapper discountRules,
            VoucherProductMultiUseRuleMapper multiUseRules, ProductAuditEventStore auditEvents,
            ProductMediaChangeStore mediaChanges, JsonMapper json) {
        this.products = products;
        this.items = items;
        this.details = details;
        this.tags = tags;
        this.cashRules = cashRules;
        this.discountRules = discountRules;
        this.multiUseRules = multiUseRules;
        this.auditEvents = auditEvents;
        this.mediaChanges = mediaChanges;
        this.json = json;
    }

    /** 远程媒体已准备；本方法内禁止任何远程调用。 */
    @Transactional
    public VoucherProduct update(MerchantAuthority authority, long shopId, long productId, int sourceVersion,
            ProductDraftSnapshot snapshot, String fingerprint, String operationId, String traceId) {
        VoucherProduct locked = products.selectOne(new QueryWrapper<VoucherProduct>()
                .eq("id", productId).eq("shop_id", shopId).last("FOR UPDATE"));
        if (locked == null) throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        VoucherReviewStatus status = VoucherReviewStatus.valueOf(locked.getReviewStatus());
        if (status != VoucherReviewStatus.DRAFT && status != VoucherReviewStatus.REJECTED) {
            throw new BusinessException(409, "VOUCHER_PRODUCT_NOT_EDITABLE", "团购券当前不可编辑");
        }
        if (!Integer.valueOf(sourceVersion).equals(locked.getVersion())) throw versionConflict();

        int affected = products.update(null, new UpdateWrapper<VoucherProduct>()
                .eq("id", productId).eq("shop_id", shopId).eq("version", sourceVersion)
                .in("review_status", VoucherReviewStatus.DRAFT.name(), VoucherReviewStatus.REJECTED.name())
                .set("title", snapshot.title()).set("sub_title", snapshot.subTitle())
                .set("cover_media_id", snapshot.coverMediaId())
                .set("detail_media_ids_json", json.writeValueAsString(snapshot.detailMediaIds()))
                .set("price_amount", snapshot.priceAmount()).set("market_amount", snapshot.marketAmount())
                .set("merchant_subsidy_amount", snapshot.merchantSubsidyAmount())
                .set("face_value_amount", snapshot.faceValueAmount())
                .set("minimum_spend_amount", snapshot.minimumSpendAmount())
                .set("total_use_count", snapshot.totalUseCount()).set("total_stock", snapshot.totalStock())
                .set("available_stock", snapshot.totalStock()).set("purchase_limit", snapshot.purchaseLimit())
                .set("sale_begin_time", snapshot.saleBeginTime()).set("sale_end_time", snapshot.saleEndTime())
                .set("validity_type", snapshot.validityType() == null ? null : snapshot.validityType().name())
                .set("valid_begin_time", snapshot.validBeginTime()).set("valid_end_time", snapshot.validEndTime())
                .set("valid_days", snapshot.validDays())
                .set("usage_rules_json", json.writeValueAsString(snapshot.usageRules()))
                .set("excluded_dates_json", json.writeValueAsString(snapshot.excludedDates()))
                .set("reservation_required", snapshot.reservationRequired())
                .set("reservation_notice", snapshot.reservationNotice()).set("stackable", snapshot.stackable())
                .set("refund_anytime", snapshot.refundAnytime()).set("refund_expired", snapshot.refundExpired())
                .set("review_status", VoucherReviewStatus.DRAFT.name()).set("sale_status", null)
                .setSql("version=version+1"));
        if (affected != 1) throw versionConflict();

        replaceItems(productId, snapshot);
        replaceStructuredContent(productId, snapshot);
        VoucherProduct updated = products.selectById(productId);
        if (updated == null || !Long.valueOf(shopId).equals(updated.getShopId())
                || !Integer.valueOf(sourceVersion + 1).equals(updated.getVersion())) {
            throw new IllegalStateException("Updated voucher product snapshot is unavailable");
        }
        auditEvents.appendDraftUpdated(authority, updated, traceId);
        mediaChanges.record(productId, sourceVersion, fingerprint, operationId, authority.id());
        return updated;
    }

    private void replaceItems(long productId, ProductDraftSnapshot snapshot) {
        items.delete(new QueryWrapper<VoucherPackageItem>().eq("product_id", productId));
        for (int index = 0; index < snapshot.packageItems().size(); index++) {
            MerchantVoucherPackageItemDTO value = snapshot.packageItems().get(index);
            requireInserted(items.insert(new VoucherPackageItem().setProductId(productId).setName(value.name())
                    .setQuantity(value.quantity()).setUnit(value.unit())
                    .setUnitPriceAmount(value.unitPriceAmount()).setSortOrder(index)), "团购券明细保存失败");
        }
    }

    private void replaceStructuredContent(long productId, ProductDraftSnapshot snapshot) {
        details.delete(new QueryWrapper<VoucherProductDetail>().eq("product_id", productId));
        for (var value : snapshot.details()) {
            requireInserted(details.insert(new VoucherProductDetail().setProductId(productId)
                    .setSectionType(value.sectionType()).setTitle(value.title()).setContent(value.content())
                    .setSortOrder(value.sortOrder())), "团购券详情保存失败");
        }
        tags.delete(new QueryWrapper<VoucherProductTag>().eq("product_id", productId));
        for (var value : snapshot.tags()) {
            requireInserted(tags.insert(new VoucherProductTag().setProductId(productId).setText(value.text())
                    .setIconKey(value.iconKey()).setColorToken(value.colorToken()).setSortOrder(value.sortOrder())),
                    "团购券标签保存失败");
        }
        cashRules.deleteById(productId);
        if (snapshot.cashRule() != null) {
            var value = snapshot.cashRule();
            requireInserted(cashRules.insert(new VoucherProductCashRule().setProductId(productId)
                    .setFaceValueAmount(value.faceValueAmount()).setMinimumSpendAmount(value.minimumSpendAmount())
                    .setDescription(value.description())), "代金券规则保存失败");
        }
        discountRules.deleteById(productId);
        if (snapshot.discountRule() != null) {
            var value = snapshot.discountRule();
            requireInserted(discountRules.insert(new VoucherProductDiscountRule().setProductId(productId)
                    .setDiscountText(value.discountText()).setApplicableScope(value.applicableScope())
                    .setUsagePeriodText(value.usagePeriodText()).setDescription(value.description())),
                    "折扣券规则保存失败");
        }
        multiUseRules.deleteById(productId);
        if (snapshot.multiUseRule() != null) {
            var value = snapshot.multiUseRule();
            requireInserted(multiUseRules.insert(new VoucherProductMultiUseRule().setProductId(productId)
                    .setTotalUseCount(value.totalUseCount()).setUseUnit(value.useUnit())
                    .setDescription(value.description())), "次卡规则保存失败");
        }
    }

    private void requireInserted(int affected, String message) {
        if (affected != 1) throw new IllegalStateException(message);
    }

    private BusinessException versionConflict() {
        return new BusinessException(409, "VOUCHER_PRODUCT_VERSION_CONFLICT", "团购券版本已变化，请重新加载");
    }
}
