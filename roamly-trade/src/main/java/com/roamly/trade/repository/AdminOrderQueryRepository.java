package com.roamly.trade.repository;

import com.roamly.trade.result.PageResult;
import com.roamly.trade.vo.VoucherOrderVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读trade订单快照，以创建时间和主键倒序提供管理端分页。 */
@Repository
public class AdminOrderQueryRepository {
    private final JdbcTemplate jdbc;

    public AdminOrderQueryRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 按主键读取原订单摘要，不锁行或补全其他服务的事实。 */
    public VoucherOrderVO find(Long id) {
        return jdbc.query("""
                SELECT id,user_id,shop_id,product_id,product_title,quantity,unit_price,
                       total_amount,pay_amount,status,create_time,pay_time,update_time,
                       payment_expire_time FROM voucher_order WHERE id=?
                """, (row, index) -> order(row), id).stream().findFirst().orElse(null);
    }

    /** 使用参数化状态过滤和long偏移，超出末页时保留请求页码。 */
    public PageResult<VoucherOrderVO> list(String status, int page, int size) {
        String where = status == null ? "" : " WHERE status=?";
        Object[] filter = status == null ? new Object[0] : new Object[]{status};
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM voucher_order" + where,
                Long.class, filter);
        long total = count == null ? 0 : count;
        long offset = ((long) page - 1) * size;
        if (offset >= total) return new PageResult<>(List.of(), page, size, total);
        Object[] arguments = status == null ? new Object[]{size, offset}
                : new Object[]{status, size, offset};
        var items = jdbc.query("""
                SELECT id,user_id,shop_id,product_id,product_title,quantity,unit_price,
                       total_amount,pay_amount,status,create_time,pay_time,update_time,
                       payment_expire_time FROM voucher_order
                """ + where + " ORDER BY create_time DESC,id DESC LIMIT ? OFFSET ?",
                (row, index) -> order(row), arguments);
        return new PageResult<>(items, page, size, total);
    }

    private VoucherOrderVO order(ResultSet row) throws SQLException {
        String status = row.getString("status");
        if (status == null) status = "PENDING_PAYMENT";
        Integer quantity = row.getObject("quantity", Integer.class);
        // 管理端原摘要构造器固定返回零补贴，不从商品或其他服务重算历史金额。
        return new VoucherOrderVO(row.getString("id"), row.getString("id"),
                row.getString("user_id"), row.getString("shop_id"), row.getString("product_id"),
                row.getString("product_title"), quantity == null ? 1 : quantity,
                row.getObject("unit_price", Long.class), row.getObject("total_amount", Long.class),
                0L, 0L, row.getObject("pay_amount", Long.class), status,
                time(row, "create_time"), time(row, "pay_time"),
                "CANCELED".equals(status) ? time(row, "update_time") : null,
                time(row, "payment_expire_time"), null, null, null, null, null, null, null, null);
    }

    private LocalDateTime time(ResultSet row, String column) throws SQLException {
        Timestamp timestamp = row.getTimestamp(column);
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
