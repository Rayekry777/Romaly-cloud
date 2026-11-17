package com.roamly.content.repository;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;

/** 本服务技术表独立提交签名nonce，不读取外域缓存或业务表。 */
@Repository
public class ProfileCountsNonceRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    public ProfileCountsNonceRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc=jdbc; transactions=new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    /** 保留65秒防重放；业务查询失败也不重新开放同一签名。 */
    public boolean claim(String caller,String nonce) {
        try {
            transactions.executeWithoutResult(status -> jdbc.update("DELETE FROM command_deduplication WHERE caller_service=? AND command_type='PROFILE_READ_NONCE' AND completed_at<CURRENT_TIMESTAMP(6)-INTERVAL 65 SECOND LIMIT 100",caller));
            return Boolean.TRUE.equals(transactions.execute(status -> {
                jdbc.update("INSERT INTO command_deduplication(caller_service,command_type,idempotency_key,request_fingerprint,response_json,completed_at) VALUES (?,'PROFILE_READ_NONCE',?,?,'{}',CURRENT_TIMESTAMP(6))",caller,nonce,"0".repeat(64));
                return true;
            }));
        } catch (DuplicateKeyException duplicate) { return false; }
    }
}
