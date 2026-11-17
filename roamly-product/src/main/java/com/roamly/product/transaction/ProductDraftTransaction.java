package com.roamly.product.transaction;

import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.enums.VoucherProductType;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在product单库短事务内原子保存空草稿和审计Outbox。 */
@Service
public class ProductDraftTransaction {
    private final VoucherProductMapper products;
    private final ProductAuditEventStore auditEvents;

    public ProductDraftTransaction(VoucherProductMapper products, ProductAuditEventStore auditEvents) {
        this.products = products;
        this.auditEvents = auditEvents;
    }

    /** 保存单体默认值并追加审计事件；方法内禁止远程调用。 */
    @Transactional
    public VoucherProduct create(MerchantAuthority authority, long shopId,
            VoucherProductType productType, String traceId) {
        VoucherProduct product = new VoucherProduct()
                .setShopId(shopId)
                .setProductType(productType.name())
                .setDetailMediaIdsJson("[]")
                .setMerchantSubsidyAmount(0L)
                .setPlatformDiscountAmount(0L)
                .setTotalStock(0)
                .setAvailableStock(0)
                .setSoldCount(0)
                .setPurchaseLimit(0)
                .setUsageRulesJson("[]")
                .setExcludedDatesJson("[]")
                .setReservationRequired(false)
                .setStackable(false)
                .setRefundAnytime(false)
                .setRefundExpired(false)
                .setReviewStatus(VoucherReviewStatus.DRAFT.name())
                .setVersion(0);
        if (products.insert(product) != 1 || product.getId() == null) {
            throw new IllegalStateException("团购券草稿创建失败");
        }
        auditEvents.appendDraftCreated(authority, product, traceId);
        return product;
    }
}
