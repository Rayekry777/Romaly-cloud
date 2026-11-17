package com.roamly.infrastructure.event;

import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Preserves one successful local command result per authenticated caller, type and idempotency key. */
public final class JdbcCommandDeduplication {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json=JsonMapper.builder().build();
    public JdbcCommandDeduplication(JdbcTemplate jdbc,PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.tx=new TransactionTemplate(manager);
    }
    public static final class FingerprintConflict extends RuntimeException {
        public FingerprintConflict() { super("Idempotency key belongs to a different request fingerprint"); }
    }
    /**
     * 无锁读取已完成命令；缺失或尚未保存成功响应时返回空，指纹冲突始终拒绝。
     *
     * <p>该方法只证明本地命令分支完成。跨服务调用方仍需结合自身的全局提交证据，
     * 不能仅凭此结果宣称Seata全局事务成功。</p>
     */
    public Optional<JsonNode> findCompleted(String caller,String type,String key,String fingerprint) {
        requireIdentity(caller,type,key,fingerprint);
        var rows=jdbc.query("SELECT request_fingerprint,response_json,completed_at FROM command_deduplication WHERE caller_service=? AND command_type=? AND idempotency_key=?",
            (rs,row)->new CompletedRow(rs.getString(1),rs.getString(2),rs.getTimestamp(3)!=null),caller,type,key);
        if(rows.isEmpty()) return Optional.empty();
        CompletedRow row=rows.getFirst();
        if(!fingerprint.equals(row.fingerprint())) throw new FingerprintConflict();
        if(!row.completed() || row.response()==null) return Optional.empty();
        return Optional.of(json.readTree(row.response()));
    }
    /** Action and successful response share a local transaction; callers translate conflict into their unchanged business error code. */
    public JsonNode execute(String caller,String type,String key,String fingerprint,Supplier<JsonNode> action) {
        requireIdentity(caller,type,key,fingerprint);
        return tx.execute(status->{
            // Upsert acquires an exclusive record lock directly. INSERT duplicate + lock upgrade
            // deadlocks when several duplicate callers hold shared locks on the same unique record.
            // Seata AT rejects an ON DUPLICATE KEY no-op that assigns a primary-key column.
            // completed_at is non-key and preserves the same lock-only behavior without changing data.
            jdbc.update("INSERT INTO command_deduplication(caller_service,command_type,idempotency_key,request_fingerprint) VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE completed_at=command_deduplication.completed_at",
                caller,type,key,fingerprint);
            String existing=jdbc.queryForObject("SELECT request_fingerprint,response_json FROM command_deduplication WHERE caller_service=? AND command_type=? AND idempotency_key=? FOR UPDATE",
                (rs,row)->{
                    if(!fingerprint.equals(rs.getString(1))) throw new FingerprintConflict();
                    return rs.getString(2);
                },caller,type,key);
            if(existing!=null) return json.readTree(existing);
            JsonNode result=java.util.Objects.requireNonNull(action.get());
            jdbc.update("UPDATE command_deduplication SET response_json=?,completed_at=CURRENT_TIMESTAMP(6) WHERE caller_service=? AND command_type=? AND idempotency_key=?",
                json.writeValueAsString(result),caller,type,key);
            return result;
        });
    }
    private void requireIdentity(String caller,String type,String key,String fingerprint) {
        if(caller==null || !caller.matches("[a-z0-9-]{1,64}") || type==null || !type.matches("[A-Za-z0-9._:-]{1,96}")
                || key==null || !key.matches("[A-Za-z0-9._:-]{8,128}") || fingerprint==null || !fingerprint.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid command identity or fingerprint");
    }
    record CompletedRow(String fingerprint,String response,boolean completed) {}
}
