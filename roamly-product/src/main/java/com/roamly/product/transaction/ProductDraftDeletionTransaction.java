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
import com.roamly.product.repository.ProductDeletionRecoveryStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在product本地短事务内删除从未提交的草稿、子表并保存审计和媒体恢复事实。 */
@Service
public class ProductDraftDeletionTransaction {
    private final VoucherProductMapper products;
    private final VoucherPackageItemMapper items;
    private final VoucherProductDetailMapper details;
    private final VoucherProductTagMapper tags;
    private final VoucherProductCashRuleMapper cashRules;
    private final VoucherProductDiscountRuleMapper discountRules;
    private final VoucherProductMultiUseRuleMapper multiUseRules;
    private final ProductAuditEventStore auditEvents;
    private final ProductDeletionRecoveryStore recoveries;

    public ProductDraftDeletionTransaction(VoucherProductMapper products, VoucherPackageItemMapper items,
            VoucherProductDetailMapper details, VoucherProductTagMapper tags,
            VoucherProductCashRuleMapper cashRules, VoucherProductDiscountRuleMapper discountRules,
            VoucherProductMultiUseRuleMapper multiUseRules, ProductAuditEventStore auditEvents,
            ProductDeletionRecoveryStore recoveries) {
        this.products = products;
        this.items = items;
        this.details = details;
        this.tags = tags;
        this.cashRules = cashRules;
        this.discountRules = discountRules;
        this.multiUseRules = multiUseRules;
        this.auditEvents = auditEvents;
        this.recoveries = recoveries;
    }

    /** 锁定并删除草稿；方法内禁止远程调用。 */
    @Transactional
    public void delete(MerchantAuthority authority, long shopId, long productId,
            String operationId, String traceId) {
        VoucherProduct product = products.selectOne(new QueryWrapper<VoucherProduct>()
                .eq("id", productId).eq("shop_id", shopId).last("FOR UPDATE"));
        if (product == null) throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        if (!VoucherReviewStatus.DRAFT.name().equals(product.getReviewStatus())
                || product.getSubmittedAt() != null) {
            throw new BusinessException(409, "VOUCHER_PRODUCT_STATE_CONFLICT", "只有从未提交的草稿可以删除");
        }
        items.delete(new QueryWrapper<VoucherPackageItem>().eq("product_id", productId));
        details.delete(new QueryWrapper<VoucherProductDetail>().eq("product_id", productId));
        tags.delete(new QueryWrapper<VoucherProductTag>().eq("product_id", productId));
        cashRules.delete(new QueryWrapper<VoucherProductCashRule>().eq("product_id", productId));
        discountRules.delete(new QueryWrapper<VoucherProductDiscountRule>().eq("product_id", productId));
        multiUseRules.delete(new QueryWrapper<VoucherProductMultiUseRule>().eq("product_id", productId));
        auditEvents.appendDraftDeleted(authority, product, traceId);
        String fingerprint = sha256(productId + ":" + shopId + ":" + authority.id());
        recoveries.record(productId, fingerprint, new ProductDeletionRecoveryStore.RecoveryPayload(
                Long.toString(productId), Long.toString(shopId), authority.id(), operationId));
        if (products.deleteById(productId) != 1) {
            throw new BusinessException(409, "VOUCHER_PRODUCT_STATE_CONFLICT", "团购券状态已变化，请重试");
        }
    }

    private String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境不支持SHA-256", exception);
        }
    }
}
