package com.roamly.merchant.event;

import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.enums.ShopGovernanceCommandType;
import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 将商户审核和门店治理的实时刷新事实与业务状态保存在同一本地事务。 */
@Repository
public class MerchantRealtimeEventStore {
    public static final String EVENT_TYPE = "MERCHANT_REVIEWED";
    static final String TOPIC = "roamly.realtime-event";
    private final JdbcOutbox outbox;
    private final JsonMapper json = JsonMapper.builder().build();

    @org.springframework.beans.factory.annotation.Autowired
    public MerchantRealtimeEventStore(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.outbox = new JdbcOutbox(jdbc, transactions);
    }

    MerchantRealtimeEventStore(JdbcOutbox outbox) {
        this.outbox = outbox;
    }

    /** 追加申请批准或驳回事实；shopId为空时保持单体驳回通知语义。 */
    public void appendApplicationDecision(MerchantApplication application, Long shopId,
            String idempotencyKey, String traceId) {
        var payload = json.createObjectNode();
        if (shopId == null) payload.putNull("shopId");
        else payload.put("shopId", shopId.toString());
        payload.put("status", application.getStatus());
        payload.put("decision", application.getReviewDecision());
        append("MerchantApplication", application.getId(), application.getVersion(), idempotencyKey,
            traceId, payload);
    }

    /** 追加门店停用或恢复事实，资源ID和shopId均保持为门店ID。 */
    public void appendShopGovernance(Shop shop, ShopGovernanceCommandType command,
            String idempotencyKey, String traceId) {
        var payload = json.createObjectNode();
        payload.put("shopId", shop.getId().toString());
        payload.put("status", shop.getStatus());
        payload.put("command", command.name());
        append("Shop", shop.getId(), shop.getVersion(), idempotencyKey, traceId, payload);
    }

    private void append(String aggregateType, Long aggregateId, long aggregateVersion,
            String idempotencyKey, String traceId, tools.jackson.databind.node.ObjectNode payload) {
        String eventId = sha256(EVENT_TYPE + "\n" + aggregateType + "\n" + aggregateId + "\n" + idempotencyKey);
        outbox.append(new DomainEvent(eventId, EVENT_TYPE, aggregateType, aggregateId.toString(),
            aggregateVersion, Instant.now(), traceId, "roamly-merchant", payload), TOPIC, null);
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
