package com.roamly.product.transaction;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.enums.VoucherSaleStatus;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在product本地短事务内完成商户下架、幂等事实和审计Outbox。 */
@Service
public class ProductOffSaleTransaction {
    private static final Set<String> SALEABLE_STATUSES = Set.of(
            VoucherSaleStatus.ON_SALE.name(), VoucherSaleStatus.SCHEDULED.name());
    private final VoucherProductMapper products;
    private final ProductAuditEventStore auditEvents;

    public ProductOffSaleTransaction(VoucherProductMapper products, ProductAuditEventStore auditEvents) {
        this.products = products;
        this.auditEvents = auditEvents;
    }

    /** 下架已审核商品；同键同请求重放既有事实，其他终态请求保持冲突。 */
    @Transactional
    public VoucherProduct offSale(MerchantAuthority authority, long shopId, long productId,
            int sourceVersion, String idempotencyKey, String rawReason, String traceId) {
        VoucherProduct product = products.selectOne(new QueryWrapper<VoucherProduct>()
                .eq("id", productId).eq("shop_id", shopId).last("FOR UPDATE"));
        if (product == null) throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        String reason = rawReason == null ? null : rawReason.trim();
        String fingerprint = fingerprint(productId, sourceVersion, reason);
        if (VoucherSaleStatus.OFF_SALE.name().equals(product.getSaleStatus())) {
            if (idempotencyKey.equals(product.getReviewIdempotencyKey())
                    && fingerprint.equals(product.getReviewRequestFingerprint())) return product;
            throw new BusinessException(409, "VOUCHER_PRODUCT_IDEMPOTENCY_CONFLICT", "下架幂等键已用于其他请求");
        }
        if (!VoucherReviewStatus.APPROVED.name().equals(product.getReviewStatus())
                || product.getSaleStatus() != null && !SALEABLE_STATUSES.contains(product.getSaleStatus())) {
            throw new BusinessException(409, "VOUCHER_PRODUCT_STATE_CONFLICT", "团购券当前状态不可下架");
        }
        if (!Integer.valueOf(sourceVersion).equals(product.getVersion())) throw versionConflict();
        int affected = products.update(null, new UpdateWrapper<VoucherProduct>()
                .eq("id", productId).eq("shop_id", shopId)
                .eq("review_status", VoucherReviewStatus.APPROVED.name()).eq("version", sourceVersion)
                .set("sale_status", VoucherSaleStatus.OFF_SALE.name())
                .set("review_idempotency_key", idempotencyKey)
                .set("review_request_fingerprint", fingerprint).setSql("version=version+1"));
        if (affected != 1) throw versionConflict();
        product.setSaleStatus(VoucherSaleStatus.OFF_SALE.name())
                .setReviewIdempotencyKey(idempotencyKey).setReviewRequestFingerprint(fingerprint)
                .setVersion(sourceVersion + 1);
        auditEvents.appendOffSale(authority, product, traceId, reason);
        return product;
    }

    /* 单体先生成64位摘要再拼接原因，超过char(64)；对完整语义串再次摘要以保留幂等规则并适配真实结构。 */
    private String fingerprint(long productId, int sourceVersion, String reason) {
        return sha256(sha256(productId + ":" + sourceVersion)
                + "|OFF_SALE|" + (reason == null ? "" : reason));
    }

    private String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行环境不支持SHA-256", exception);
        }
    }

    private BusinessException versionConflict() {
        return new BusinessException(409, "VOUCHER_PRODUCT_VERSION_CONFLICT", "团购券版本已变化，请重新加载");
    }
}
