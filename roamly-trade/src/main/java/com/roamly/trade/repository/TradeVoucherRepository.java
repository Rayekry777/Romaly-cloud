package com.roamly.trade.repository;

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
                   merchant_subsidy_amount,platform_discount_amount,customer_paid_amount,
                   refund_anytime,refund_expired,status,
                   valid_begin_time,expire_time,create_time,update_time)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?, 'UNUSED',?,?,?,?)
                """, voucher.userId(), voucher.orderId(), voucher.sequence(), voucher.productId(),
                voucher.shopId(), voucher.code(), voucher.codeHash(), voucher.codeLast4(),
                voucher.totalUseCount(), voucher.totalUseCount(), voucher.saleAmount(),
                voucher.merchantSubsidyAmount(), voucher.platformDiscountAmount(),
                voucher.customerPaidAmount(), voucher.refundAnytime(), voucher.refundExpired(),
                voucher.validFrom(), voucher.expireTime(),
                voucher.issuedAt(), voucher.issuedAt());
    }

    /** 按不可逆券码摘要读取核销所需最小事实，不返回完整券码。 */
    public RedemptionVoucher findByCodeHash(String codeHash) {
        List<RedemptionVoucher> rows = jdbc.query("""
                SELECT id,user_id,product_id,shop_id,voucher_code_last4,remaining_use_count,status,
                       valid_begin_time,expire_time
                  FROM user_voucher
                 WHERE voucher_code_hmac=?
                """, (result, row) -> voucher(result), codeHash);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 按券ID读取商户二维码预览的最小券事实。 */
    public RedemptionVoucher findForRedemption(long voucherId) {
        List<RedemptionVoucher> rows = jdbc.query("""
                SELECT id,user_id,product_id,shop_id,voucher_code_last4,remaining_use_count,status,
                       valid_begin_time,expire_time
                  FROM user_voucher
                 WHERE id=?
                """, (result, row) -> voucher(result), voucherId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 按消费者和券ID读取二维码签发所需最小券事实。 */
    public RedemptionVoucher findForConsumer(long voucherId, long userId) {
        List<RedemptionVoucher> rows = jdbc.query("""
                SELECT id,user_id,product_id,shop_id,voucher_code_last4,remaining_use_count,status,
                       valid_begin_time,expire_time
                  FROM user_voucher
                 WHERE id=? AND user_id=?
                """, (result, row) -> voucher(result), voucherId, userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 读取一张券已经固定的二维码事实。 */
    public QrCode findQrByVoucherId(long voucherId) {
        List<QrCode> rows = jdbc.query("""
                SELECT voucher_id,user_id,token_key,token_version,expire_time
                  FROM user_voucher_qr_code
                 WHERE voucher_id=?
                """, (result, row) -> qr(result), voucherId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 按随机定位键读取二维码事实，不接受动态列名输入。 */
    public QrCode findQrByTokenKey(String tokenKey) {
        List<QrCode> rows = jdbc.query("""
                SELECT voucher_id,user_id,token_key,token_version,expire_time
                  FROM user_voucher_qr_code
                 WHERE token_key=?
                """, (result, row) -> qr(result), tokenKey);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 首次打开用户券时插入固定二维码定位事实。 */
    public int insertQr(QrCode qrCode) {
        return jdbc.update("""
                INSERT INTO user_voucher_qr_code
                  (voucher_id,user_id,token_key,token_version,expire_time)
                VALUES (?,?,?,?,?)
                """, qrCode.voucherId(), qrCode.userId(), qrCode.tokenKey(),
                qrCode.version(), qrCode.expireTime());
    }

    private RedemptionVoucher voucher(java.sql.ResultSet result) throws java.sql.SQLException {
        return new RedemptionVoucher(result.getLong("id"), result.getLong("user_id"),
                        result.getLong("product_id"), result.getLong("shop_id"),
                        result.getString("voucher_code_last4"),
                        result.getObject("remaining_use_count", Integer.class), result.getString("status"),
                        result.getTimestamp("valid_begin_time") == null ? null
                                : result.getTimestamp("valid_begin_time").toLocalDateTime(),
                        result.getTimestamp("expire_time") == null ? null
                                : result.getTimestamp("expire_time").toLocalDateTime());
    }

    private QrCode qr(java.sql.ResultSet result) throws java.sql.SQLException {
        return new QrCode(result.getLong("voucher_id"), result.getLong("user_id"),
                result.getString("token_key"), result.getInt("token_version"),
                result.getTimestamp("expire_time") == null ? null
                        : result.getTimestamp("expire_time").toLocalDateTime());
    }

    /** 单张券的持久化快照。 */
    public record IssuedVoucher(long userId, long orderId, int sequence, long productId,
            long shopId, String code, String codeHash, String codeLast4, int totalUseCount,
            long saleAmount, long merchantSubsidyAmount, long platformDiscountAmount,
            long customerPaidAmount, boolean refundAnytime, boolean refundExpired,
            LocalDateTime validFrom, LocalDateTime expireTime, LocalDateTime issuedAt) {}

    /** 核销预览只读券事实。 */
    public record RedemptionVoucher(long id, long userId, long productId, long shopId, String codeLast4,
            Integer remainingUseCount, String status, LocalDateTime validFrom,
            LocalDateTime expireTime) {}

    /** 固定二维码的签名输入事实。 */
    public record QrCode(long voucherId, long userId, String tokenKey, int version,
            LocalDateTime expireTime) {}
}
