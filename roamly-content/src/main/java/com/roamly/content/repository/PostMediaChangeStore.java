package com.roamly.content.repository;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 保存动态创建/更新事实及platform媒体提交回执，支持提交窗口恢复。 */
@Repository
public class PostMediaChangeStore {
    private static final String EVENT_TYPE = "PostChanged";
    private static final String COMMIT_COMMAND = "PostMediaCommit";
    private final JdbcTemplate jdbc;
    private final JdbcOutbox outbox;
    private final JsonMapper json = JsonMapper.builder().build();

    public record PendingChange(String eventId, String operationId, String requestFingerprint,
            List<Long> mediaIds) {
        public PendingChange { mediaIds = List.copyOf(mediaIds); }
    }

    public PostMediaChangeStore(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.outbox = new JdbcOutbox(jdbc, transactions);
    }

    /** 与动态及媒体关系共享本地事务追加已提交事实。 */
    public void append(String eventId, Long postId, Long userId, String operationId,
            String requestFingerprint, List<Long> mediaIds, String traceId) {
        append("UPDATED", eventId, postId, userId, operationId,
                requestFingerprint, mediaIds, traceId);
    }

    /** 与新动态共享本地事务追加创建事实，供关注流等消费者异步处理。 */
    public void appendCreated(String eventId, Long postId, Long userId, String operationId,
            String requestFingerprint, List<Long> mediaIds, String traceId) {
        append("CREATED", eventId, postId, userId, operationId,
                requestFingerprint, mediaIds, traceId);
    }

    private void append(String action, String eventId, Long postId, Long userId, String operationId,
            String requestFingerprint, List<Long> mediaIds, String traceId) {
        var payload = json.createObjectNode();
        payload.put("action", action);
        payload.put("userId", userId.toString());
        payload.put("operationId", operationId);
        payload.put("requestFingerprint", requestFingerprint);
        var ids = payload.putArray("mediaIds");
        mediaIds.forEach(id -> ids.add(id.toString()));
        Instant now = Instant.now();
        outbox.append(new DomainEvent(eventId, EVENT_TYPE, "Post", postId.toString(),
                now.toEpochMilli(), now, traceId, "roamly-content", payload),
                "roamly.domain-event", null);
    }

    /** platform确认后记录本地回执，重复确认保持幂等。 */
    public void confirm(String eventId, String operationId) {
        jdbc.update("""
            INSERT INTO command_deduplication(
              caller_service,command_type,idempotency_key,request_fingerprint,response_json,completed_at)
            VALUES('roamly-content',?,?,?,JSON_OBJECT('committed',TRUE),CURRENT_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE
              response_json=IF(request_fingerprint=VALUES(request_fingerprint),VALUES(response_json),response_json),
              completed_at=IF(request_fingerprint=VALUES(request_fingerprint),VALUES(completed_at),completed_at)
            """, COMMIT_COMMAND, eventId, operationId);
    }

    /** 读取最新未确认更新，供相同公开请求补齐platform确认。 */
    public PendingChange findUnconfirmed(Long postId) {
        List<PendingChange> found = jdbc.query("""
            SELECT e.event_id,e.payload FROM event_outbox e
            LEFT JOIN command_deduplication c
              ON c.caller_service='roamly-content' AND c.command_type=?
             AND c.idempotency_key=e.event_id
            WHERE e.event_type=? AND e.aggregate_type='Post' AND e.aggregate_id=?
              AND c.idempotency_key IS NULL
            ORDER BY e.created_at DESC,e.event_id DESC LIMIT 1
            """, (result, row) -> {
                var payload = json.readTree(result.getString("payload"));
                var mediaIds = new ArrayList<Long>();
                payload.path("mediaIds").forEach(value -> mediaIds.add(Long.parseLong(value.asString())));
                return new PendingChange(result.getString("event_id"),
                        payload.path("operationId").asString(),
                        payload.path("requestFingerprint").asString(), mediaIds);
            }, COMMIT_COMMAND, EVENT_TYPE, postId.toString());
        return found.isEmpty() ? null : found.getFirst();
    }
}
