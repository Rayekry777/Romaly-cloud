package com.roamly.product.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** 在product本地事务保存跨服务媒体提交的恢复凭据。 */
@Repository
public class ProductMediaChangeStore {
    private static final String CALLER = "roamly-product";
    private static final String COMMAND = "VoucherProductDraftUpdate";
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public ProductMediaChangeStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void record(Long productId, Integer sourceVersion, String fingerprint,
            String operationId, String merchantAccountId) {
        RecoveryPayload payload = new RecoveryPayload(productId.toString(), sourceVersion,
                operationId, merchantAccountId, false);
        int inserted = jdbc.update("""
                INSERT INTO command_deduplication
                    (caller_service, command_type, idempotency_key, request_fingerprint, response_json)
                VALUES (?, ?, ?, ?, CAST(? AS JSON))
                """, CALLER, COMMAND, key(productId, sourceVersion), fingerprint, json.writeValueAsString(payload));
        if (inserted != 1) throw new IllegalStateException("商品媒体恢复凭据保存失败");
    }

    public Optional<RecoveryRecord> find(Long productId, Integer sourceVersion) {
        List<RecoveryRecord> values = jdbc.query("""
                SELECT request_fingerprint, response_json, completed_at
                FROM command_deduplication
                WHERE caller_service=? AND command_type=? AND idempotency_key=?
                """, (rs, row) -> new RecoveryRecord(rs.getString("request_fingerprint"),
                json.readValue(rs.getString("response_json"), RecoveryPayload.class),
                rs.getObject("completed_at", LocalDateTime.class) != null),
                CALLER, COMMAND, key(productId, sourceVersion));
        return values.stream().findFirst();
    }

    public void markCommitted(Long productId, Integer sourceVersion) {
        Optional<RecoveryRecord> record = find(productId, sourceVersion);
        if (record.isEmpty()) throw new IllegalStateException("商品媒体恢复凭据不存在");
        RecoveryPayload old = record.get().payload();
        RecoveryPayload committed = new RecoveryPayload(old.productId(), old.sourceVersion(),
                old.operationId(), old.merchantAccountId(), true);
        int affected = jdbc.update("""
                UPDATE command_deduplication
                SET response_json=CAST(? AS JSON), completed_at=CURRENT_TIMESTAMP(6)
                WHERE caller_service=? AND command_type=? AND idempotency_key=?
                """, json.writeValueAsString(committed), CALLER, COMMAND, key(productId, sourceVersion));
        if (affected != 1) throw new IllegalStateException("商品媒体恢复凭据确认失败");
    }

    private String key(Long productId, Integer sourceVersion) {
        return "voucher-update:" + productId + ":" + sourceVersion;
    }

    public record RecoveryRecord(String fingerprint, RecoveryPayload payload, boolean completed) {}

    public record RecoveryPayload(String productId, Integer sourceVersion, String operationId,
            String merchantAccountId, boolean mediaCommitted) {}
}
