package com.roamly.product.repository;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 在product自有技术表保存内部签名nonce，供多实例共同防重放。 */
@Repository
public class ProductInternalRequestNonceRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public ProductInternalRequestNonceRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public boolean claim(String caller, String nonce) {
        try {
            tx.executeWithoutResult(status -> jdbc.update("""
                    DELETE FROM command_deduplication
                    WHERE caller_service=? AND command_type='INTERNAL_REQUEST_NONCE'
                      AND completed_at < CURRENT_TIMESTAMP(6) - INTERVAL 65 SECOND LIMIT 100
                    """, caller));
            return Boolean.TRUE.equals(tx.execute(status -> {
                jdbc.update("""
                        INSERT INTO command_deduplication
                          (caller_service,command_type,idempotency_key,request_fingerprint,response_json,completed_at)
                        VALUES (?,'INTERNAL_REQUEST_NONCE',?,?,'{}',CURRENT_TIMESTAMP(6))
                        """, caller, nonce, "0".repeat(64));
                return true;
            }));
        } catch (DuplicateKeyException exception) {
            return false;
        }
    }
}
