package com.roamly.merchant.repository;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Instant;
import java.time.Duration;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 保存点评本地提交事实及platform媒体提交回执，为后续无人恢复提供依据。 */
@Repository
public class ReviewMediaChangeStore {
    private static final String EVENT_TYPE = "ShopReviewChanged";
    private static final String COMMIT_COMMAND = "ReviewMediaCommit";
    private final JdbcTemplate jdbc;
    private final JdbcOutbox outbox;
    private final JsonMapper json = JsonMapper.builder().build();

    /** merchant已提交但platform确认回执尚未落库的媒体变更。 */
    public record PendingChange(String eventId, String operationId, List<Long> mediaIds) {
        public PendingChange { mediaIds = List.copyOf(mediaIds); }
    }

    /** 可由后台任务恢复的最新点评媒体变更。 */
    public record RecoverableChange(String eventId, Long reviewId, String operationId, List<Long> mediaIds) {
        public RecoverableChange { mediaIds = List.copyOf(mediaIds); }
    }

    public ReviewMediaChangeStore(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.outbox = new JdbcOutbox(jdbc, transactions);
    }

    /** 与点评事实及聚合更新共享本地事务追加恢复信息。 */
    public void append(String eventId, String action, Long reviewId, Long shopId, Long userId,
            String operationId, List<Long> mediaIds, String traceId) {
        var payload = json.createObjectNode();
        payload.put("action", action);
        payload.put("shopId", shopId.toString());
        payload.put("userId", userId.toString());
        payload.put("operationId", operationId);
        var ids = payload.putArray("mediaIds");
        mediaIds.forEach(id -> ids.add(id.toString()));
        outbox.append(new DomainEvent(eventId, EVENT_TYPE, "ShopReview", reviewId.toString(),
                Instant.now().toEpochMilli(), Instant.now(), traceId, "roamly-merchant", payload),
                "roamly.domain-event", null);
    }

    /** platform确认提交后记录本地回执，重复确认保持幂等。 */
    public void confirm(String eventId, String operationId) {
        jdbc.update("""
            INSERT INTO command_deduplication(
              caller_service,command_type,idempotency_key,request_fingerprint,response_json,completed_at)
            VALUES('roamly-merchant',?,?,?,JSON_OBJECT('committed',TRUE),CURRENT_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE
              response_json=IF(request_fingerprint=VALUES(request_fingerprint),VALUES(response_json),response_json),
              completed_at=IF(request_fingerprint=VALUES(request_fingerprint),VALUES(completed_at),completed_at)
            """, COMMIT_COMMAND, eventId, operationId);
    }

    /** 读取最近一个未确认变更，供原公开请求在提交后失败窗口继续向前恢复。 */
    public PendingChange findUnconfirmed(Long reviewId, String action) {
        List<PendingChange> found = jdbc.query("""
            SELECT e.event_id,e.payload FROM event_outbox e
            LEFT JOIN command_deduplication c
              ON c.caller_service='roamly-merchant' AND c.command_type=?
             AND c.idempotency_key=e.event_id
            WHERE e.event_type=? AND e.aggregate_type='ShopReview' AND e.aggregate_id=?
              AND JSON_UNQUOTE(JSON_EXTRACT(e.payload,'$.action'))=?
              AND c.idempotency_key IS NULL
            ORDER BY e.created_at DESC,e.event_id DESC LIMIT 1
            """, (result, row) -> {
                var payload = json.readTree(result.getString("payload"));
                String operationId = payload.path("operationId").asString();
                var mediaIds = new ArrayList<Long>();
                payload.path("mediaIds").forEach(value -> mediaIds.add(Long.parseLong(value.asString())));
                if (operationId.isBlank()) throw new IllegalStateException("点评媒体恢复操作ID缺失");
                return new PendingChange(result.getString("event_id"), operationId, mediaIds);
            }, COMMIT_COMMAND, EVENT_TYPE, reviewId.toString(), action);
        return found.isEmpty() ? null : found.getFirst();
    }

    /** 有限读取超过保护窗口且尚无提交回执的最新点评媒体变更。 */
    public List<RecoverableChange> findRecoverable(int limit, Duration minimumAge) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("恢复批次必须在1到100之间");
        Timestamp cutoff = Timestamp.from(Instant.now().minus(minimumAge));
        return jdbc.query("""
            SELECT e.event_id,e.aggregate_id,e.payload FROM event_outbox e
            LEFT JOIN command_deduplication c
              ON c.caller_service='roamly-merchant' AND c.command_type=?
             AND c.idempotency_key=e.event_id
             AND c.request_fingerprint=JSON_UNQUOTE(JSON_EXTRACT(e.payload,'$.operationId'))
             AND c.response_json IS NOT NULL
            WHERE e.event_type=? AND e.aggregate_type='ShopReview'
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
            """, (result, row) -> parseRecoverable(result.getString("event_id"),
                    result.getString("aggregate_id"), result.getString("payload")),
                COMMIT_COMMAND, EVENT_TYPE, cutoff, limit);
    }

    private RecoverableChange parseRecoverable(String eventId, String aggregateId, String payloadValue) {
        try {
            long reviewId = Long.parseLong(aggregateId);
            if (reviewId <= 0) throw new NumberFormatException();
            var payload = json.readTree(payloadValue);
            String operationId = payload.path("operationId").asString();
            if (operationId.isBlank()) throw new IllegalStateException("点评媒体恢复操作ID缺失");
            var mediaIds = new ArrayList<Long>();
            payload.path("mediaIds").forEach(value -> {
                long mediaId = Long.parseLong(value.asString());
                if (mediaId <= 0) throw new IllegalStateException("点评媒体恢复资源ID无效");
                mediaIds.add(mediaId);
            });
            return new RecoverableChange(eventId, reviewId, operationId, mediaIds);
        } catch (NumberFormatException exception) {
            throw new IllegalStateException("点评媒体恢复点评ID无效", exception);
        }
    }
}
