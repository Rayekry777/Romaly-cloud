package com.roamly.product.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** 保存商品删除本地提交后等待platform媒体确认的恢复凭据。 */
@Repository
public class ProductDeletionRecoveryStore {
    private static final String CALLER = "roamly-product";
    private static final String COMMAND = "VoucherProductDraftDelete";
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public ProductDeletionRecoveryStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** 在商品删除本地事务内记录恢复所需的最小事实。 */
    public void record(Long productId, String fingerprint, RecoveryPayload payload) {
        int inserted = jdbc.update("""
                INSERT INTO command_deduplication
                    (caller_service, command_type, idempotency_key, request_fingerprint, response_json)
                VALUES (?, ?, ?, ?, CAST(? AS JSON))
                """, CALLER, COMMAND, key(productId), fingerprint, json.writeValueAsString(payload));
        if (inserted != 1) throw new IllegalStateException("商品删除恢复凭据保存失败");
    }

    /** 读取尚未完成platform媒体确认的删除事实。 */
    public Optional<RecoveryRecord> find(Long productId) {
        List<RecoveryRecord> values = jdbc.query("""
                SELECT request_fingerprint,response_json FROM command_deduplication
                WHERE caller_service=? AND command_type=? AND idempotency_key=?
                """, (rs, row) -> new RecoveryRecord(rs.getString("request_fingerprint"),
                json.readValue(rs.getString("response_json"), RecoveryPayload.class)),
                CALLER, COMMAND, key(productId));
        return values.stream().findFirst();
    }

    /** platform已确认媒体清理后移除临时恢复凭据，恢复普通重复删除的404语义。 */
    public void remove(Long productId) {
        int affected = jdbc.update("""
                DELETE FROM command_deduplication
                WHERE caller_service=? AND command_type=? AND idempotency_key=?
                """, CALLER, COMMAND, key(productId));
        if (affected != 1) throw new IllegalStateException("商品删除恢复凭据清理失败");
    }

    private String key(Long productId) {
        return "voucher-delete:" + productId;
    }

    public record RecoveryRecord(String fingerprint, RecoveryPayload payload) {}
    public record RecoveryPayload(String productId, String shopId, String merchantAccountId,
            String operationId) {}
}
