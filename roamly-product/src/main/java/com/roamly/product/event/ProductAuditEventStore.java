package com.roamly.product.event;

import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.api.discovery.DiscoveryProductSnapshot;
import com.roamly.api.event.DomainEvent;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 将商品写操作审计与商品事实保存在product同一本地事务。 */
@Repository
public class ProductAuditEventStore {
    public static final String EVENT_TYPE = "OperationAuditRecorded";
    public static final String DISCOVERY_EVENT_TYPE = "ProductDiscoveryChanged";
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
        appendDiscoveryChanged(product, stableTraceId);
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
        appendDiscoveryChanged(product, stableTraceId);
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
        appendDiscoveryChanged(product, stableTraceId);
    }

    /** 追加发现域所需的完整商品展示快照；投影消费者不得回查交易事实。 */
    public void appendDiscoveryChanged(VoucherProduct product, String traceId) {
        appendDiscoveryChanged(product, traceId, null);
    }

    /** 追加交易分支商品快照；携带XID的事件必须等待Seata明确终态后才允许发布。 */
    public void appendDiscoveryChanged(VoucherProduct product, String traceId, String globalXid) {
        String eventId = UUID.randomUUID().toString();
        String stableTraceId = traceId == null || traceId.isBlank() ? eventId : traceId;
        LocalDateTime occurredAt = product.getUpdateTime() == null
                ? LocalDateTime.now() : product.getUpdateTime();
        var snapshot = new DiscoveryProductSnapshot(product.getId(), product.getShopId(),
                product.getTitle(), product.getSubTitle(), product.getProductType(),
                product.getPriceAmount(), product.getMarketAmount(), product.getTotalUseCount(),
                value(product.getSoldCount()), value(product.getAvailableStock()),
                product.getReviewStatus(), product.getSaleStatus(), product.getSaleBeginTime(),
                product.getSaleEndTime(), value(product.getVersion()), occurredAt);
        outbox.append(new DomainEvent(eventId, DISCOVERY_EVENT_TYPE, "VoucherProduct",
                product.getId().toString(), value(product.getVersion()), Instant.now(), stableTraceId,
                "roamly-product", json.valueToTree(snapshot)), TOPIC, globalXid);
    }

    /** 仅由全局事务发起方在Seata切面成功返回后确认同XID的product事件。 */
    public void markGlobalCommitted(String globalXid) {
        if (globalXid == null || globalXid.isBlank()) return;
        outbox.resolveGlobalOutcome(globalXid, JdbcOutbox.GlobalOutcome.COMMITTED,
                "seata-global-transaction-returned-success");
    }

    private int value(Integer value) {
        return value == null ? 0 : value;
    }
}
