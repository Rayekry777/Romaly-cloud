package com.roamly.trade.repository;

import com.roamly.trade.result.PageResult;
import com.roamly.trade.vo.VoucherOrderVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 商户订单只读trade历史快照，所有计数与分页都限定权威门店。 */
@Repository
public class MerchantOrderQueryRepository {
    private final JdbcTemplate jdbc;
    public MerchantOrderQueryRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 状态精确筛选，不把REFUNDING扩展为消费者售后页签，也不补全其他服务展示。 */
    public PageResult<VoucherOrderVO> list(Long shopId, String status, int page, int size) {
        var args = new ArrayList<Object>(); args.add(shopId);
        String where = " WHERE shop_id=?";
        if (status != null) { where += " AND status=?"; args.add(status); }
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM voucher_order" + where, Long.class, args.toArray());
        long total = count == null ? 0 : count;
        long offset = ((long) page - 1) * size;
        if (offset >= total) return new PageResult<>(List.of(), page, size, total);
        args.add(size); args.add(offset);
        var items = jdbc.query("""
                SELECT id,user_id,shop_id,product_id,product_title,quantity,unit_price,total_amount,
                       pay_amount,status,create_time,pay_time,update_time,payment_expire_time
                FROM voucher_order
                """ + where + " ORDER BY create_time DESC,id DESC LIMIT ? OFFSET ?",
                (row, index) -> snapshot(row), args.toArray());
        return new PageResult<>(items, page, size, total);
    }

    private VoucherOrderVO snapshot(ResultSet row) throws SQLException {
        String status = row.getString("status");
        if (status == null) status = "PENDING_PAYMENT";
        Integer quantity = row.getObject("quantity", Integer.class);
        // 单体商户端使用紧凑构造器，补贴为零；不改写或重新解释原订单中的真实补贴。
        return new VoucherOrderVO(row.getString("id"), row.getString("id"), row.getString("user_id"),
                row.getString("shop_id"), row.getString("product_id"), row.getString("product_title"),
                quantity == null ? 1 : quantity, row.getObject("unit_price", Long.class),
                row.getObject("total_amount", Long.class), 0L, 0L, row.getObject("pay_amount", Long.class), status,
                time(row, "create_time"), time(row, "pay_time"), "CANCELED".equals(status) ? time(row, "update_time") : null,
                time(row, "payment_expire_time"), null, null, null, null, null, null, null, null);
    }
    private LocalDateTime time(ResultSet row, String name) throws SQLException {
        var time = row.getTimestamp(name);
        return time == null ? null : time.toLocalDateTime();
    }
}
