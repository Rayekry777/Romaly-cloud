package com.roamly.merchant.repository;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 在merchant本地Outbox保存头像替换事实，并为提交后释放提供恢复快照。 */
@Repository
public class MerchantAvatarChangeStore {
    static final String EVENT_TYPE = "MerchantAvatarChanged";
    private static final String RELEASE_COMMAND = "MerchantAvatarRelease";
    private final JdbcTemplate jdbc;
    private final JdbcOutbox outbox;
    private final JsonMapper json = JsonMapper.builder().build();

    public MerchantAvatarChangeStore(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.outbox = new JdbcOutbox(jdbc, transactions);
    }

    /** 与账号引用更新共享事务追加可发布、可恢复的头像替换事实。 */
    public void append(String eventId, Long accountId, Long mediaId, Long previousMediaId,
            long version, String traceId) {
        var payload = json.createObjectNode();
        payload.put("mediaId", mediaId.toString());
        if (previousMediaId == null) payload.putNull("previousMediaId");
        else payload.put("previousMediaId", previousMediaId.toString());
        outbox.append(new DomainEvent(eventId, EVENT_TYPE, "MerchantAccount", accountId.toString(), version,
                Instant.now(), traceId, "roamly-merchant", payload), "roamly.domain-event", null);
    }

    /** 读取已提交头像事实；只返回本服务生成的精确事件类型和聚合。 */
    public Optional<AvatarChange> find(String eventId, Long accountId, Long mediaId) {
        return jdbc.query("""
                SELECT payload FROM event_outbox
                WHERE event_id=? AND event_type=? AND aggregate_type='MerchantAccount'
                  AND aggregate_id=? AND producer_service='roamly-merchant' AND global_outcome='COMMITTED'
                """, (rs, row) -> parse(rs.getString(1), mediaId),
                eventId, EVENT_TYPE, accountId.toString()).stream().findFirst();
    }

    /** 判断提交后的platform释放命令是否已有本地成功回执。 */
    public boolean isReleaseConfirmed(String eventId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM command_deduplication
                WHERE caller_service='roamly-merchant' AND command_type=?
                  AND idempotency_key=? AND request_fingerprint=? AND response_json IS NOT NULL
                """, Integer.class, RELEASE_COMMAND, eventId, eventId);
        return count != null && count == 1;
    }

    /** 在远程幂等释放成功后记录本地回执，供精确重试和后续恢复判定。 */
    public void confirmRelease(String eventId) {
        jdbc.update("""
                INSERT INTO command_deduplication(
                  caller_service,command_type,idempotency_key,request_fingerprint,response_json,completed_at)
                VALUES ('roamly-merchant',?,?,?,JSON_OBJECT('released',TRUE),CURRENT_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE
                  response_json=IF(request_fingerprint=VALUES(request_fingerprint),VALUES(response_json),response_json),
                  completed_at=IF(request_fingerprint=VALUES(request_fingerprint),VALUES(completed_at),completed_at)
                """, RELEASE_COMMAND, eventId, eventId);
    }

    private AvatarChange parse(String payload, Long expectedMediaId) {
        JsonNode value = json.readTree(payload);
        Long mediaId = parseId(value.path("mediaId").asString());
        if (!expectedMediaId.equals(mediaId)) throw new IllegalStateException("头像恢复事实与请求不一致");
        String previous = value.path("previousMediaId").isNull()
                ? null : value.path("previousMediaId").asString(null);
        return new AvatarChange(mediaId, previous == null ? null : parseId(previous));
    }

    private Long parseId(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw new IllegalStateException("头像恢复事实包含无效ID", exception);
        }
    }

    /** 已提交头像替换的最小恢复信息。 */
    public record AvatarChange(Long mediaId, Long previousMediaId) {}
}
