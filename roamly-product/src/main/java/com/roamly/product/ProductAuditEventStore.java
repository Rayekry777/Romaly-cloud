package com.roamly.product;

import com.ray.entity.VoucherProduct;
import com.roamly.api.event.DomainEvent;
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
        String eventId = UUID.randomUUID().toString();
        String stableTraceId = traceId == null || traceId.isBlank() ? eventId : traceId;
        var command = new AuditAppendCommand("MERCHANT", authority.id(),
                "MERCHANT_VOUCHER_DRAFT_CREATED", "VOUCHER_PRODUCT", product.getId().toString(),
                "SUCCEEDED", null, stableTraceId);
        outbox.append(new DomainEvent(eventId, EVENT_TYPE, "VoucherProduct", product.getId().toString(),
                product.getVersion(), Instant.now(), stableTraceId, "roamly-product",
                json.valueToTree(command)), TOPIC, null);
    }
}
