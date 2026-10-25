package com.roamly.trade;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只写trade自有用户券实例，订单内序号和券码唯一约束为最终幂等边界。 */
@Repository
public class TradeVoucherRepository {
    private final JdbcTemplate jdbc;

    public TradeVoucherRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 返回订单已发券数量。 */
    public long countByOrder(long orderId) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM user_voucher WHERE order_id=?",
                Long.class, orderId);
        return count == null ? 0 : count;
    }

    /** 判断订单内指定序号是否已经发放。 */
    public boolean exists(long orderId, int sequence) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_voucher WHERE order_id=? AND sequence_no=?",
                Integer.class, orderId, sequence);
        return count != null && count > 0;
    }

    /** 追加一张不可变金额快照的用户券。 */
    public int insert(IssuedVoucher voucher) {
        return jdbc.update("""
                INSERT INTO user_voucher
                  (user_id,order_id,sequence_no,product_id,shop_id,voucher_code,voucher_code_hmac,
                   voucher_code_last4,total_use_count,remaining_use_count,sale_amount,
                   merchant_subsidy_amount,platform_discount_amount,customer_paid_amount,status,
                   valid_begin_time,expire_time,create_time,update_time)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,'UNUSED',?,?,?,?)
                """, voucher.userId(), voucher.orderId(), voucher.sequence(), voucher.productId(),
                voucher.shopId(), voucher.code(), voucher.codeHash(), voucher.codeLast4(),
                voucher.totalUseCount(), voucher.totalUseCount(), voucher.saleAmount(),
                voucher.merchantSubsidyAmount(), voucher.platformDiscountAmount(),
                voucher.customerPaidAmount(), voucher.validFrom(), voucher.expireTime(),
                voucher.issuedAt(), voucher.issuedAt());
    }

    /** 按不可逆券码摘要读取核销所需最小事实，不返回完整券码。 */
    public RedemptionVoucher findByCodeHash(String codeHash) {
        List<RedemptionVoucher> rows = jdbc.query("""
                SELECT id,product_id,shop_id,voucher_code_last4,remaining_use_count,status,
                       valid_begin_time,expire_time
                  FROM user_voucher
                 WHERE voucher_code_hmac=?
                """, (result, row) -> new RedemptionVoucher(result.getLong("id"),
                        result.getLong("product_id"), result.getLong("shop_id"),
                        result.getString("voucher_code_last4"),
                        result.getObject("remaining_use_count", Integer.class), result.getString("status"),
                        result.getTimestamp("valid_begin_time") == null ? null
                                : result.getTimestamp("valid_begin_time").toLocalDateTime(),
                        result.getTimestamp("expire_time") == null ? null
                                : result.getTimestamp("expire_time").toLocalDateTime()), codeHash);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 单张券的持久化快照。 */
    public record IssuedVoucher(long userId, long orderId, int sequence, long productId,
            long shopId, String code, String codeHash, String codeLast4, int totalUseCount,
            long saleAmount, long merchantSubsidyAmount, long platformDiscountAmount,
            long customerPaidAmount, LocalDateTime validFrom, LocalDateTime expireTime,
            LocalDateTime issuedAt) {}

    /** 核销预览只读券事实。 */
    public record RedemptionVoucher(long id, long productId, long shopId, String codeLast4,
            Integer remainingUseCount, String status, LocalDateTime validFrom,
            LocalDateTime expireTime) {}
}
