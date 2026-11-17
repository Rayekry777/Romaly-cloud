package com.roamly.trade.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** trade核销事实仓储；所有SQL只访问trade自有表。 */
@Repository
public class TradeRedemptionRepository {
    private final JdbcTemplate jdbc;
    public TradeRedemptionRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Redemption findByShopAndKey(long shopId, String key) {
        return one("SELECT * FROM voucher_redemption WHERE shop_id=? AND idempotency_key=?", shopId, key);
    }
    public Redemption findByPreviewHash(String hash) {
        return one("SELECT * FROM voucher_redemption WHERE preview_token_hash=?", hash);
    }
    public Redemption findById(long id) { return one("SELECT * FROM voucher_redemption WHERE id=?", id); }
    public Redemption lockById(long id) {
        return one("SELECT * FROM voucher_redemption WHERE id=? FOR UPDATE", id);
    }

    public Voucher findVoucher(long id) { return voucher(false, id); }
    public Voucher lockVoucher(long id) { return voucher(true, id); }

    public OrderFact findOrder(long id) {
        List<OrderFact> rows = jdbc.query("""
                SELECT id,order_source,deal_channel,promoter_role,promoter_name,content_address,
                       create_time,pay_time FROM voucher_order WHERE id=?
                """, (rs, row) -> new OrderFact(rs.getLong("id"), rs.getString("order_source"),
                rs.getString("deal_channel"), rs.getString("promoter_role"),
                rs.getString("promoter_name"), rs.getString("content_address"),
                time(rs, "create_time"), time(rs, "pay_time")), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 在数据库内汇总指定门店闭开时间区间的成功核销事实。 */
    public DailySummary summarizeSuccessful(long shopId, LocalDateTime from,
            LocalDateTime to) {
        return jdbc.queryForObject("""
                SELECT COUNT(DISTINCT voucher_id) redeemed_voucher_count,
                       COALESCE(SUM(GREATEST(use_count,0)),0) redemption_count,
                       COALESCE(SUM(sale_amount),0) sale_amount,
                       COALESCE(SUM(merchant_subsidy_amount),0) merchant_subsidy_amount,
                       COALESCE(SUM(platform_discount_amount),0) platform_subsidy_amount,
                       COALESCE(SUM(customer_paid_amount),0) customer_paid_amount,
                       COALESCE(SUM(service_fee_amount),0) service_fee_amount,
                       COALESCE(SUM(estimated_income_amount),0) estimated_income_amount
                  FROM voucher_redemption
                 WHERE shop_id=? AND status='SUCCEEDED'
                   AND redeemed_time>=? AND redeemed_time<?
                """, (rs, row) -> new DailySummary(
                rs.getLong("redeemed_voucher_count"), rs.getLong("redemption_count"),
                rs.getLong("sale_amount"), rs.getLong("merchant_subsidy_amount"),
                rs.getLong("platform_subsidy_amount"), rs.getLong("customer_paid_amount"),
                rs.getLong("service_fee_amount"), rs.getLong("estimated_income_amount")),
                shopId, from, to);
    }

    public int decrementVoucher(long id, int before, int after, LocalDateTime now) {
        String status = after == 0 ? "USED" : "PARTIALLY_USED";
        return jdbc.update("""
                UPDATE user_voucher SET remaining_use_count=?,status=?,use_time=?,update_time=?
                 WHERE id=? AND remaining_use_count=? AND status IN ('UNUSED','PARTIALLY_USED')
                """, after, status, after == 0 ? now : null, now, id, before);
    }

    /** 撤销一次使用；券行已由调用方锁定，条件仍防止错误状态被恢复。 */
    public int restoreVoucher(long id, int before, int after, String status, LocalDateTime now) {
        return jdbc.update("""
                UPDATE user_voucher SET remaining_use_count=?,status=?,use_time=NULL,update_time=?
                 WHERE id=? AND remaining_use_count=? AND status IN ('USED','PARTIALLY_USED')
                """, after, status, now, id, before);
    }

    /** 从永久核销事实计算版本，不依赖可清理的Outbox；调用方必须已锁定券行。 */
    public int nextVoucherEventVersion(long voucherId) {
        Long current = jdbc.queryForObject("""
                SELECT COUNT(*) + COALESCE(SUM(status='REVERSED'),0)
                  FROM voucher_redemption WHERE voucher_id=?
                """, Long.class, voucherId);
        return Math.toIntExact((current == null ? 0L : current) + 1L);
    }

    public int reverse(long id, long operatorId, String reason, LocalDateTime now) {
        return jdbc.update("""
                UPDATE voucher_redemption
                   SET status='REVERSED',reversal_reason=?,reversed_by_account_id=?,
                       reversed_time=?,update_time=?
                 WHERE id=? AND status='SUCCEEDED'
                """, reason, operatorId, now, now, id);
    }

    public int insert(Redemption value) {
        return jdbc.update("""
                INSERT INTO voucher_redemption
                  (id,voucher_id,order_id,product_id,shop_id,merchant_account_id,product_title,
                   product_cover,shop_name,operator_name,redemption_method,merchant_note,use_count,
                   status,sale_amount,merchant_subsidy_amount,platform_discount_amount,
                   customer_paid_amount,service_fee_base_amount,service_fee_rate_bps,
                   service_fee_amount,estimated_income_amount,idempotency_key,preview_token_hash,
                   redeemed_time,create_time,update_time)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,1,'SUCCEEDED',?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, value.id(), value.voucherId(), value.orderId(), value.productId(), value.shopId(),
                value.operatorId(), value.productTitle(), value.productCover(), value.shopName(),
                value.operatorName(), value.method(), value.merchantNote(), value.saleAmount(),
                value.merchantSubsidyAmount(), value.platformDiscountAmount(), value.customerPaidAmount(),
                value.serviceFeeBaseAmount(), value.serviceFeeRateBps(), value.serviceFeeAmount(),
                value.estimatedIncomeAmount(), value.idempotencyKey(), value.previewTokenHash(),
                value.redeemedTime(), value.redeemedTime(), value.redeemedTime());
    }

    private Redemption one(String sql, Object... args) {
        List<Redemption> rows = jdbc.query(sql, (rs, row) -> redemption(rs), args);
        return rows.isEmpty() ? null : rows.getFirst();
    }
    private Voucher voucher(boolean lock, long id) {
        List<Voucher> rows = jdbc.query("""
                SELECT id,user_id,order_id,product_id,shop_id,voucher_code,voucher_code_last4,total_use_count,
                       remaining_use_count,sale_amount,merchant_subsidy_amount,
                       platform_discount_amount,customer_paid_amount,status,valid_begin_time,expire_time
                  FROM user_voucher WHERE id=?
                """ + (lock ? " FOR UPDATE" : ""), (rs, row) -> new Voucher(
                rs.getLong("id"), rs.getLong("user_id"), rs.getLong("order_id"),
                rs.getLong("product_id"), rs.getLong("shop_id"), rs.getString("voucher_code"),
                rs.getString("voucher_code_last4"),
                rs.getInt("total_use_count"), rs.getInt("remaining_use_count"),
                rs.getLong("sale_amount"), rs.getLong("merchant_subsidy_amount"),
                rs.getLong("platform_discount_amount"), rs.getLong("customer_paid_amount"),
                rs.getString("status"), time(rs, "valid_begin_time"), time(rs, "expire_time")), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }
    private Redemption redemption(ResultSet rs) throws SQLException {
        return new Redemption(rs.getLong("id"), rs.getLong("voucher_id"), rs.getLong("order_id"),
                rs.getLong("product_id"), rs.getLong("shop_id"), rs.getLong("merchant_account_id"),
                rs.getString("product_title"), rs.getString("product_cover"), rs.getString("shop_name"),
                rs.getString("operator_name"), rs.getString("redemption_method"), rs.getString("merchant_note"),
                rs.getString("status"), rs.getLong("sale_amount"), rs.getLong("merchant_subsidy_amount"),
                rs.getLong("platform_discount_amount"), rs.getLong("customer_paid_amount"),
                rs.getLong("service_fee_base_amount"), rs.getInt("service_fee_rate_bps"),
                rs.getLong("service_fee_amount"), rs.getLong("estimated_income_amount"),
                rs.getString("idempotency_key"), rs.getString("preview_token_hash"),
                time(rs, "redeemed_time"), time(rs, "reversed_time"), rs.getString("reversal_reason"));
    }
    private static LocalDateTime time(ResultSet rs, String name) throws SQLException {
        var value = rs.getTimestamp(name); return value == null ? null : value.toLocalDateTime();
    }

    public record Voucher(long id, long userId, long orderId, long productId, long shopId,
            String voucherCode, String codeLast4, int totalUseCount, int remainingUseCount, long saleAmount,
            long merchantSubsidyAmount, long platformDiscountAmount, long customerPaidAmount,
            String status, LocalDateTime validFrom, LocalDateTime expireTime) {}
    public record OrderFact(long id, String orderSource, String dealChannel, String promoterRole,
            String promoterName, String contentAddress, LocalDateTime orderTime, LocalDateTime paidTime) {}
    public record DailySummary(long redeemedVoucherCount, long redemptionCount, long saleAmount,
            long merchantSubsidyAmount, long platformSubsidyAmount, long customerPaidAmount,
            long serviceFeeAmount, long estimatedIncomeAmount) {}
    public record Redemption(long id, long voucherId, long orderId, long productId, long shopId,
            long operatorId, String productTitle, String productCover, String shopName,
            String operatorName, String method, String merchantNote, String status, long saleAmount,
            long merchantSubsidyAmount, long platformDiscountAmount, long customerPaidAmount,
            long serviceFeeBaseAmount, int serviceFeeRateBps, long serviceFeeAmount,
            long estimatedIncomeAmount, String idempotencyKey, String previewTokenHash,
            LocalDateTime redeemedTime, LocalDateTime reversedTime, String reversalReason) {}
}
