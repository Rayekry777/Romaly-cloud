package com.roamly.merchant.repository;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 保存入驻提交意图，使platform调用前后进程退出都可由后台安全续办。 */
@Repository
public class ApplicationSubmissionRecoveryStore {
    private static final String EVENT_TYPE = "MerchantApplicationSubmissionRequested";
    private static final String COMMAND_TYPE = "ApplicationSubmissionRecovery";
    private final JdbcTemplate jdbc;
    private final JdbcOutbox outbox;
    private final TransactionTemplate requiresNew;
    private final JsonMapper json = JsonMapper.builder().build();

    public ApplicationSubmissionRecoveryStore(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.outbox = new JdbcOutbox(jdbc, transactions);
        this.requiresNew = new TransactionTemplate(transactions);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public PreparedIntent prepare(Long applicationId, Long accountId, Integer applicationVersion,
            String externalKey, ApplicationMediaCommand command, String traceId) {
        String eventId = UUID.randomUUID().toString();
        String fingerprint = fingerprint(applicationVersion, externalKey, command);
        var payload = json.createObjectNode();
        payload.put("merchantAccountId", accountId.toString());
        payload.put("applicationVersion", applicationVersion);
        payload.put("externalIdempotencyKey", externalKey);
        payload.put("requestFingerprint", fingerprint);
        payload.put("licenseMediaId", command.licenseMediaId());
        var gallery = payload.putArray("galleryMediaIds");
        command.galleryMediaIds().forEach(gallery::add);
        requiresNew.executeWithoutResult(status -> outbox.append(new DomainEvent(eventId, EVENT_TYPE,
                "MerchantApplication", applicationId.toString(), applicationVersion.longValue(), Instant.now(),
                traceId, "roamly-merchant", payload), "roamly.domain-event", null));
        return new PreparedIntent(eventId, fingerprint);
    }

    /** 确定性业务拒绝不允许后台改变为成功。 */
    public void cancel(String eventId, String reason) {
        requiresNew.executeWithoutResult(status -> jdbc.update("""
            UPDATE event_outbox SET global_outcome='ROLLED_BACK',outcome_evidence=?
            WHERE event_id=? AND event_type=? AND global_outcome='COMMITTED'
            """, reason, eventId, EVENT_TYPE));
    }

    /** 与merchant提交事实共享事务保存成功回执。 */
    public void confirm(String eventId, String fingerprint) {
        jdbc.update("""
            INSERT INTO command_deduplication(
              caller_service,command_type,idempotency_key,request_fingerprint,response_json,completed_at)
            VALUES('roamly-merchant',?,?,?,JSON_OBJECT('committed',TRUE),CURRENT_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE
              response_json=IF(request_fingerprint=VALUES(request_fingerprint),VALUES(response_json),response_json),
              completed_at=IF(request_fingerprint=VALUES(request_fingerprint),VALUES(completed_at),completed_at)
            """, COMMAND_TYPE, eventId, fingerprint);
    }

    public List<RecoverableIntent> findRecoverable(int limit, Duration minimumAge) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("恢复批次必须在1到100之间");
        return jdbc.query("""
            SELECT e.event_id,e.aggregate_id,e.payload FROM event_outbox e
            LEFT JOIN command_deduplication c
              ON c.caller_service='roamly-merchant' AND c.command_type=?
             AND c.idempotency_key=e.event_id
             AND c.request_fingerprint=JSON_UNQUOTE(JSON_EXTRACT(e.payload,'$.requestFingerprint'))
             AND c.response_json IS NOT NULL
            WHERE e.event_type=? AND e.aggregate_type='MerchantApplication'
              AND e.producer_service='roamly-merchant' AND e.global_outcome='COMMITTED'
              AND e.created_at<=? AND c.idempotency_key IS NULL
              AND NOT EXISTS (
                SELECT 1 FROM event_outbox newer
                WHERE newer.event_type=e.event_type AND newer.aggregate_type=e.aggregate_type
                  AND newer.aggregate_id=e.aggregate_id AND newer.producer_service=e.producer_service
                  AND newer.global_outcome='COMMITTED'
                  AND (newer.created_at>e.created_at
                    OR (newer.created_at=e.created_at AND newer.event_id>e.event_id)))
            ORDER BY e.created_at,e.event_id LIMIT ?
            """, (result, row) -> parse(result.getString("event_id"),
                    result.getString("aggregate_id"), result.getString("payload")),
                COMMAND_TYPE, EVENT_TYPE, Timestamp.from(Instant.now().minus(minimumAge)), limit);
    }

    private RecoverableIntent parse(String eventId, String applicationIdValue, String payloadValue) {
        try {
            long applicationId = Long.parseLong(applicationIdValue);
            var payload = json.readTree(payloadValue);
            long accountId = Long.parseLong(payload.path("merchantAccountId").asString());
            int version = payload.path("applicationVersion").asInt(-1);
            String externalKey = payload.path("externalIdempotencyKey").asString();
            String fingerprint = payload.path("requestFingerprint").asString();
            String licenseMediaId = payload.path("licenseMediaId").asString();
            var gallery = new ArrayList<String>();
            payload.path("galleryMediaIds").forEach(value -> gallery.add(value.asString()));
            if (applicationId <= 0 || accountId <= 0 || version < 0 || externalKey.isBlank()
                    || fingerprint.length() != 64 || licenseMediaId.isBlank()) {
                throw new IllegalStateException("入驻提交恢复载荷无效");
            }
            return new RecoverableIntent(eventId, applicationId, accountId, version, externalKey,
                    fingerprint, new ApplicationMediaCommand(Long.toString(accountId),
                            Long.toString(applicationId), licenseMediaId, gallery));
        } catch (NumberFormatException exception) {
            throw new IllegalStateException("入驻提交恢复ID无效", exception);
        }
    }

    private String fingerprint(Integer version, String externalKey, ApplicationMediaCommand command) {
        try {
            String value = version + "\n" + externalKey + "\n" + json.writeValueAsString(command);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public record PreparedIntent(String eventId, String fingerprint) {}
    public record RecoverableIntent(String eventId, Long applicationId, Long accountId,
            Integer applicationVersion, String externalKey, String fingerprint,
            ApplicationMediaCommand command) {
        public RecoverableIntent { command = new ApplicationMediaCommand(command.merchantAccountId(),
                command.applicationId(), command.licenseMediaId(), List.copyOf(command.galleryMediaIds())); }
    }
}
