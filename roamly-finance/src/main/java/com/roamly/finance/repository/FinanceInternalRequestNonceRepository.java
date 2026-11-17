package com.roamly.finance.repository;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 在finance自有技术表保存内部签名nonce，供多实例共同防重放。 */
@Repository
public class FinanceInternalRequestNonceRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    /** 绑定finance专属数据源并使用独立短事务保存nonce。 */
    public FinanceInternalRequestNonceRepository(
            JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 原子领取签名nonce；重复nonce返回false。 */
    public boolean claim(String caller, String nonce) {
        try {
            transaction.executeWithoutResult(status -> jdbc.update("""
                    DELETE FROM command_deduplication
                    WHERE caller_service=? AND command_type='INTERNAL_REQUEST_NONCE'
                      AND completed_at < CURRENT_TIMESTAMP(6) - INTERVAL 65 SECOND LIMIT 100
                    """, caller));
            return Boolean.TRUE.equals(transaction.execute(status -> {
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
