package com.roamly.platform.repository;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

/** 在自有技术表中短期保存服务签名nonce，多实例共享防重放，不读取identity Redis。 */
@Repository
public class InternalRequestNonceRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    public InternalRequestNonceRepository(JdbcTemplate jdbc,PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.tx=new TransactionTemplate(manager);tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    /** nonce单独提交，业务回滚不会再次开放同一签名；仅清理当前caller的过期技术nonce。 */
    public boolean claim(String caller,String nonce) {
        try {
            tx.executeWithoutResult(status->jdbc.update("DELETE FROM command_deduplication WHERE caller_service=? AND command_type='INTERNAL_REQUEST_NONCE' AND completed_at < CURRENT_TIMESTAMP(6) - INTERVAL 65 SECOND LIMIT 100",caller));
            return Boolean.TRUE.equals(tx.execute(status->{
                jdbc.update("INSERT INTO command_deduplication(caller_service,command_type,idempotency_key,request_fingerprint,response_json,completed_at) VALUES (?,'INTERNAL_REQUEST_NONCE',?,?,'{}',CURRENT_TIMESTAMP(6))",caller,nonce,"0".repeat(64));
                return true;
            }));
        } catch(DuplicateKeyException exception) { return false; }
    }
}
