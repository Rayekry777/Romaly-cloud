package com.roamly.product;

import com.ray.entity.VoucherProduct;
import com.ray.enums.VoucherReviewStatus;
import com.roamly.api.event.DomainEvent;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 将商品写操作审计与商品事实保存在product同一本地事务。 */
@Repository
public class ProductAuditEventStore {
    public static final String EVENT_TYPE = "OperationAuditRecorded";
    static final String TOPIC = "roamly.domain-event";
    private final JdbcOutbox outbox;
    private final JsonMapper json = JsonMapper.builder().build();

    @org.springframework.beans.factory.annotation.Autowired
    public ProductAuditEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this(new JdbcOutbox(jdbc, transactions));
    }

    ProductAuditEventStore(JdbcOutbox outbox) {
        this.outbox = outbox;
    }

    /** 追加商户创建空草稿的成功事实；消息发送始终在事务提交后执行。 */
    public void appendDraftCreated(MerchantAuthority authority, VoucherProduct product, String traceId) {
        append(authority, product, traceId, "MERCHANT_VOUCHER_DRAFT_CREATED");
    }

    /** 追加商户完整覆盖商品草稿的成功事实。 */
    public void appendDraftUpdated(MerchantAuthority authority, VoucherProduct product, String traceId) {
        append(authority, product, traceId, "MERCHANT_VOUCHER_DRAFT_UPDATED");
    }

    /** 追加商户删除从未提交草稿的成功事实。 */
    public void appendDraftDeleted(MerchantAuthority authority, VoucherProduct product, String traceId) {
        append(authority, product, traceId, "MERCHANT_VOUCHER_DRAFT_DELETED");
    }

    /** 追加商户复制商品草稿的成功事实，并保留源商品ID。 */
    public void appendDraftCopied(MerchantAuthority authority, VoucherProduct product,
            Long sourceProductId, String traceId) {
        append(authority, product, traceId, "MERCHANT_VOUCHER_DRAFT_COPIED",
                "sourceProductId=" + sourceProductId);
    }

    /** 追加商户提交商品审核的成功事实。 */
    public void appendSubmitted(MerchantAuthority authority, VoucherProduct product, String traceId) {
        append(authority, product, traceId, "MERCHANT_VOUCHER_SUBMITTED");
    }

    /** 追加商户主动下架商品的成功事实。 */
    public void appendOffSale(MerchantAuthority authority, VoucherProduct product,
            String traceId, String reason) {
        append(authority, product, traceId, "MERCHANT_VOUCHER_OFF_SALE", reason);
    }

    /** 追加管理员调整单份平台补贴的成功事实。 */
    public void appendPlatformSubsidyUpdated(AdminAuthority authority, VoucherProduct product,
            String traceId, long previousAmount, long amount) {
        String eventId = UUID.randomUUID().toString();
        String stableTraceId = traceId == null || traceId.isBlank() ? eventId : traceId;
        var command = new AuditAppendCommand("ADMIN", authority.id(),
                "VOUCHER_PLATFORM_SUBSIDY_UPDATED", "VOUCHER_PRODUCT", product.getId().toString(),
                "SUCCEEDED", "每份平台补贴(分): " + previousAmount + " -> " + amount, stableTraceId);
        outbox.append(new DomainEvent(eventId, EVENT_TYPE, "VoucherProduct", product.getId().toString(),
                product.getVersion(), Instant.now(), stableTraceId, "roamly-product",
                json.valueToTree(command)), TOPIC, null);
    }

    /** 追加管理员通过或驳回商品审核的成功事实。 */
    public void appendReviewDecided(AdminAuthority authority, VoucherProduct product,
            String traceId, String rejectionReason) {
        String eventId = UUID.randomUUID().toString();
        String stableTraceId = traceId == null || traceId.isBlank() ? eventId : traceId;
        String action = VoucherReviewStatus.REJECTED.name().equals(product.getReviewStatus())
                ? "VOUCHER_REJECTED" : "VOUCHER_APPROVED";
        var command = new AuditAppendCommand("ADMIN", authority.id(), action,
                "VOUCHER_PRODUCT", product.getId().toString(), "SUCCEEDED",
                rejectionReason, stableTraceId);
        outbox.append(new DomainEvent(eventId, EVENT_TYPE, "VoucherProduct", product.getId().toString(),
                product.getVersion(), Instant.now(), stableTraceId, "roamly-product",
                json.valueToTree(command)), TOPIC, null);
    }

    private void append(MerchantAuthority authority, VoucherProduct product, String traceId, String action) {
        append(authority, product, traceId, action, null);
    }

    private void append(MerchantAuthority authority, VoucherProduct product,
            String traceId, String action, String detail) {
        String eventId = UUID.randomUUID().toString();
        String stableTraceId = traceId == null || traceId.isBlank() ? eventId : traceId;
        var command = new AuditAppendCommand("MERCHANT", authority.id(),
                action, "VOUCHER_PRODUCT", product.getId().toString(),
                "SUCCEEDED", detail, stableTraceId);
        outbox.append(new DomainEvent(eventId, EVENT_TYPE, "VoucherProduct", product.getId().toString(),
                product.getVersion(), Instant.now(), stableTraceId, "roamly-product",
                json.valueToTree(command)), TOPIC, null);
    }
}
