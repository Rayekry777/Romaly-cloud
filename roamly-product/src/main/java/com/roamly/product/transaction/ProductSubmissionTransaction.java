package com.roamly.product.transaction;

import com.roamly.product.service.impl.ProductDraftValidator;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.roamly.product.entity.VoucherPackageItem;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在product本地短事务内完成提交校验、状态推进、幂等事实与审计Outbox。 */
@Service
public class ProductSubmissionTransaction {
    private final VoucherProductMapper products;
    private final VoucherPackageItemMapper items;
    private final ProductDraftValidator validator;
    private final ProductAuditEventStore auditEvents;

    public ProductSubmissionTransaction(VoucherProductMapper products, VoucherPackageItemMapper items,
            ProductDraftValidator validator, ProductAuditEventStore auditEvents) {
        this.products = products;
        this.items = items;
        this.validator = validator;
        this.auditEvents = auditEvents;
    }

    /** 同一幂等键和商品版本返回既有PENDING事实，异指纹或异键保持单体冲突。 */
    @Transactional
    public VoucherProduct submit(MerchantAuthority authority, long shopId, long productId,
            int sourceVersion, String idempotencyKey, String traceId) {
        VoucherProduct product = products.selectOne(new QueryWrapper<VoucherProduct>()
                .eq("id", productId).eq("shop_id", shopId).last("FOR UPDATE"));
        if (product == null) throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        String fingerprint = fingerprint(productId, sourceVersion);
        if (VoucherReviewStatus.PENDING.name().equals(product.getReviewStatus())) {
            if (idempotencyKey.equals(product.getSubmissionIdempotencyKey())
                    && fingerprint.equals(product.getSubmissionRequestFingerprint())) return product;
            throw new BusinessException(
                    409, "VOUCHER_PRODUCT_IDEMPOTENCY_CONFLICT", "团购券提交幂等键与既有请求冲突");
        }
        if (!VoucherReviewStatus.DRAFT.name().equals(product.getReviewStatus())) {
            throw new BusinessException(409, "VOUCHER_PRODUCT_STATE_CONFLICT", "团购券当前状态不可提交");
        }
        if (!Integer.valueOf(sourceVersion).equals(product.getVersion())) throw versionConflict();
        List<VoucherPackageItem> packageItems = items.selectList(
                new QueryWrapper<VoucherPackageItem>().eq("product_id", productId).orderByAsc("sort_order", "id"));
        validator.validateComplete(product, packageItems);
        LocalDateTime now = LocalDateTime.now();
        int affected = products.update(null, new UpdateWrapper<VoucherProduct>()
                .eq("id", productId).eq("shop_id", shopId)
                .eq("review_status", VoucherReviewStatus.DRAFT.name()).eq("version", sourceVersion)
                .set("review_status", VoucherReviewStatus.PENDING.name()).set("sale_status", null)
                .set("submission_idempotency_key", idempotencyKey)
                .set("submission_request_fingerprint", fingerprint).set("submitted_at", now)
                .set("available_stock", product.getTotalStock()).setSql("version=version+1"));
        if (affected != 1) throw versionConflict();
        product.setReviewStatus(VoucherReviewStatus.PENDING.name()).setSaleStatus(null)
                .setSubmissionIdempotencyKey(idempotencyKey).setSubmissionRequestFingerprint(fingerprint)
                .setSubmittedAt(now).setAvailableStock(product.getTotalStock()).setVersion(sourceVersion + 1);
        auditEvents.appendSubmitted(authority, product, traceId);
        return product;
    }

    private String fingerprint(Long productId, Integer version) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(
                    (productId + ":" + version).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境不支持SHA-256", exception);
        }
    }

    private BusinessException versionConflict() {
        return new BusinessException(
                409, "VOUCHER_PRODUCT_VERSION_CONFLICT", "团购券版本已变化，请重新加载");
    }
}
