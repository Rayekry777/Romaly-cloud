package com.roamly.trade.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 仅修改trade本店核销备注；以核销行锁避免完整Entity更新覆盖并发履约状态。 */
@Repository
public class RedemptionNoteRepository {
    private final JdbcTemplate jdbc;

    public RedemptionNoteRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 短事务内重新确认门店归属，缺失及跨店统一返回false。 */
    public boolean lock(long id, long shopId) {
        return !jdbc.queryForList("SELECT id FROM voucher_redemption WHERE id=? AND shop_id=? FOR UPDATE",
                Long.class, id, shopId).isEmpty();
    }

    /** 只覆盖备注列；相同值仍允许成功并留下本次审计。 */
    public void update(long id, long shopId, String note) {
        jdbc.update("UPDATE voucher_redemption SET merchant_note=? WHERE id=? AND shop_id=?", note, id, shopId);
    }
}
