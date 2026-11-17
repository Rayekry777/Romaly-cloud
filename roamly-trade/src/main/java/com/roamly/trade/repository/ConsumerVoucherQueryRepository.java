package com.roamly.trade.repository;

import com.roamly.trade.result.PageResult;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 券包只访问trade自有事实，惰性过期使用与单体一致的数据库时钟。 */
@Repository
public class ConsumerVoucherQueryRepository {
    private static final String COLUMNS = "id,voucher_code,order_id,product_id,shop_id,status,valid_begin_time,expire_time,use_time";
    private final JdbcTemplate jdbc;
    public ConsumerVoucherQueryRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 只刷新本人到期未使用券，不修改次卡、退款、核销、二维码或事件事实。 */
    public int expire(Long userId) {
        return jdbc.update("UPDATE user_voucher SET status='EXPIRED' WHERE user_id=? AND status='UNUSED' "
                + "AND expire_time IS NOT NULL AND expire_time<=NOW()", userId);
    }

    /** 归属直接进入查询条件，他人券和不存在的券统一返回空。 */
    public VoucherRow find(Long id, Long userId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM user_voucher WHERE id=? AND user_id=?",
                (row, index) -> snapshot(row), id, userId).stream().findFirst().orElse(null);
    }

    /** 先按本人及状态过滤再计数分页，保留单体创建时间倒序及Long偏移。 */
    public PageResult<VoucherRow> list(Long userId, String status, int page, int size) {
        var args = new ArrayList<Object>(); args.add(userId);
        String where = " WHERE user_id=?";
        if (status != null) { where += " AND status=?"; args.add(status); }
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM user_voucher" + where, Long.class, args.toArray());
        long total = count == null ? 0 : count;
        long offset = ((long) page - 1) * size;
        if (offset >= total) return new PageResult<>(List.of(), page, size, total);
        args.add(size); args.add(offset);
        var items = jdbc.query("SELECT " + COLUMNS + " FROM user_voucher" + where
                + " ORDER BY create_time DESC LIMIT ? OFFSET ?", (row, index) -> snapshot(row), args.toArray());
        return new PageResult<>(items, page, size, total);
    }

    /** 内部最小券事实；不读取二维码密钥、HMAC或其他服务Entity。 */
    public record VoucherRow(String id, String voucherCode, String orderId, String productId, String shopId,
            String status, LocalDateTime validFrom, LocalDateTime expireTime, LocalDateTime usedTime) {}

    private VoucherRow snapshot(ResultSet row) throws SQLException {
        return new VoucherRow(row.getString("id"), row.getString("voucher_code"), row.getString("order_id"),
                row.getString("product_id"), row.getString("shop_id"), row.getString("status"),
                time(row, "valid_begin_time"), time(row, "expire_time"), time(row, "use_time"));
    }
    private LocalDateTime time(ResultSet row, String name) throws SQLException {
        var value = row.getTimestamp(name);
        return value == null ? null : value.toLocalDateTime();
    }
}
