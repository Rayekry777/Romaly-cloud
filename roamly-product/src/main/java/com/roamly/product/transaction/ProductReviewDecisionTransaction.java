package com.roamly.product.transaction;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在product本地短事务内执行审核决策，并原子追加管理员审计Outbox。 */
@Service
public class ProductReviewDecisionTransaction {
    private final VoucherProductMapper products;
    private final ProductAuditEventStore audits;

    public ProductReviewDecisionTransaction(VoucherProductMapper products, ProductAuditEventStore audits) {
        this.products = products;
        this.audits = audits;
    }

    /** 锁定商品并执行幂等审核；重复的同一请求返回首次提交结果。 */
    @Transactional
    public VoucherProduct decide(AdminAuthority authority, long productId, int version,
            String idempotencyKey, String rejectionReason, String traceId) {
        VoucherProduct product = products.selectOne(new QueryWrapper<VoucherProduct>()
                .eq("id", productId).last("FOR UPDATE"));
        if (product == null) {
            throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购券不存在");
        }
        boolean approving = rejectionReason == null;
        String decision = approving
                ? VoucherReviewStatus.APPROVED.name() : VoucherReviewStatus.REJECTED.name();
        String fingerprint = fingerprint(productId, version, decision, rejectionReason);
        if (!VoucherReviewStatus.PENDING.name().equals(product.getReviewStatus())) {
            if (idempotencyKey.equals(product.getReviewIdempotencyKey())
                    && fingerprint.equals(product.getReviewRequestFingerprint())) {
                return product;
            }
            throw conflict("VOUCHER_REVIEW_ALREADY_DECIDED", "团购券已完成审核");
        }
        if (!Objects.equals(product.getVersion(), version)) {
            throw conflict("VOUCHER_REVIEW_VERSION_CONFLICT", "团购券版本已变化，请重新加载");
        }
        long reviewerId = Long.parseLong(authority.id());
        LocalDateTime reviewedAt = LocalDateTime.now().withNano(0);
        int affected = products.update(null, new UpdateWrapper<VoucherProduct>()
                .eq("id", productId)
                .eq("review_status", VoucherReviewStatus.PENDING.name())
                .eq("version", version)
                .set("review_status", decision)
                // 单体基线在PENDING商品上计算生效销售状态时得到null，迁移必须保留该结果。
                .set("sale_status", null)
                .set("rejection_reason", rejectionReason)
                .set("review_decision", decision)
                .set("review_idempotency_key", idempotencyKey)
                .set("review_request_fingerprint", fingerprint)
                .set("reviewed_at", reviewedAt)
                .set("reviewer_admin_id", reviewerId)
                .setSql("version=version+1"));
        if (affected != 1) {
            throw conflict("VOUCHER_REVIEW_VERSION_CONFLICT", "团购券审核状态已变化，请重试");
        }
        product.setReviewStatus(decision)
                .setSaleStatus(null)
                .setRejectionReason(rejectionReason)
                .setReviewDecision(decision)
                .setReviewIdempotencyKey(idempotencyKey)
                .setReviewRequestFingerprint(fingerprint)
                .setReviewedAt(reviewedAt)
                .setReviewerAdminId(reviewerId)
                .setVersion(version + 1);
        audits.appendReviewDecided(authority, product, traceId, rejectionReason);
        return product;
    }

    private String fingerprint(long productId, int version, String decision, String rejectionReason) {
        String source = productId + "|" + version + "|" + decision + "|"
                + Objects.toString(rejectionReason, "");
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK缺少SHA-256算法", exception);
        }
    }

    private BusinessException conflict(String code, String message) {
        return new BusinessException(409, code, message);
    }
}
