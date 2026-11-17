package com.roamly.finance.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 商户售后查询仅读取finance自有退款、逐券和支付事实。 */
@Repository
public class MerchantRefundQueryRepository {
    private final JdbcTemplate jdbc;

    public MerchantRefundQueryRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 按门店、状态和精确关键词稳定分页。 */
    public FinanceRefundRepository.RefundPage findPage(long shopId, List<String> statuses,
            boolean keywordApplied, Long possibleId, Long codeVoucherId, int page, int size) {
        StringBuilder where = new StringBuilder("shop_id=?");
        List<Object> parameters = new ArrayList<>();
        parameters.add(shopId);
        if (!statuses.isEmpty()) {
            where.append(" AND status IN (")
                    .append(String.join(",", Collections.nCopies(statuses.size(), "?"))).append(')');
            parameters.addAll(statuses);
        }
        appendKeyword(where, parameters, keywordApplied, possibleId, codeVoucherId);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM voucher_refund WHERE " + where,
                Long.class, parameters.toArray());
        List<Object> pageParameters = new ArrayList<>(parameters);
        pageParameters.add(size);
        pageParameters.add((long) (page - 1) * size);
        List<FinanceRefundRepository.Refund> rows = jdbc.query(
                "SELECT * FROM voucher_refund WHERE " + where
                        + " ORDER BY created_time DESC,id DESC LIMIT ? OFFSET ?",
                (rs, row) -> refund(rs), pageParameters.toArray());
        return new FinanceRefundRepository.RefundPage(rows, total == null ? 0 : total);
    }

    /** 按门店隐藏查询单条退款，不存在与跨店均返回空。 */
    public FinanceRefundRepository.Refund findByShop(long refundId, long shopId) {
        List<FinanceRefundRepository.Refund> rows = jdbc.query(
                "SELECT * FROM voucher_refund WHERE id=? AND shop_id=?",
                (rs, row) -> refund(rs), refundId, shopId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 活动退款集合只来自逐券表与主表的三个有效状态。 */
    public Set<Long> findActiveVoucherIds(long orderId) {
        return Set.copyOf(jdbc.query("""
                SELECT DISTINCT i.voucher_id
                  FROM voucher_refund_item i
                  JOIN voucher_refund r ON r.id=i.refund_id
                 WHERE r.order_id=? AND r.status IN ('REQUESTED','PROCESSING','SUCCEEDED')
                """, (rs, row) -> rs.getLong("voucher_id"), orderId));
    }

    /** 批量读取每个订单ID最新支付事实的渠道。 */
    public Map<Long, String> findLatestPaymentProviders(List<Long> orderIds) {
        if (orderIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(orderIds.size(), "?"));
        List<PaymentRow> rows = jdbc.query("""
                SELECT p.order_id,p.provider
                  FROM payment_transaction p
                 WHERE p.order_id IN (%s)
                   AND NOT EXISTS (
                       SELECT 1 FROM payment_transaction newer
                        WHERE newer.order_id=p.order_id
                          AND (newer.created_time>p.created_time
                               OR (newer.created_time=p.created_time AND newer.id>p.id)))
                """.formatted(placeholders),
                (rs, row) -> new PaymentRow(rs.getLong("order_id"), rs.getString("provider")),
                orderIds.toArray());
        Map<Long, String> result = new LinkedHashMap<>();
        rows.forEach(row -> result.put(row.orderId(), row.provider()));
        return Collections.unmodifiableMap(new LinkedHashMap<>(result));
    }

    private void appendKeyword(StringBuilder where, List<Object> parameters,
            boolean applied, Long possibleId, Long codeVoucherId) {
        if (!applied) return;
        if (possibleId == null && codeVoucherId == null) {
            where.append(" AND 1=0");
            return;
        }
        List<String> branches = new ArrayList<>();
        if (possibleId != null) {
            branches.add("id=?"); branches.add("order_id=?"); branches.add("voucher_id=?");
            parameters.add(possibleId); parameters.add(possibleId); parameters.add(possibleId);
        }
        if (codeVoucherId != null) {
            branches.add("voucher_id=?");
            branches.add("EXISTS (SELECT 1 FROM voucher_refund_item ri"
                    + " WHERE ri.refund_id=voucher_refund.id AND ri.voucher_id=?)");
            parameters.add(codeVoucherId); parameters.add(codeVoucherId);
        }
        where.append(" AND (").append(branches.stream().collect(Collectors.joining(" OR "))).append(')');
    }

    private FinanceRefundRepository.Refund refund(ResultSet rs) throws SQLException {
        return new FinanceRefundRepository.Refund(rs.getLong("id"), rs.getLong("voucher_id"),
                rs.getLong("order_id"), rs.getLong("user_id"), rs.getLong("shop_id"),
                rs.getLong("amount"), rs.getString("status"), rs.getString("reason"),
                rs.getString("description"), rs.getString("product_title"),
                rs.getString("payment_provider"), rs.getString("source"),
                rs.getString("reject_reason"), rs.getString("failure_code"),
                rs.getString("failure_message"), rs.getString("provider_refund_no"),
                rs.getString("decision_status"), rs.getString("execution_status"),
                nullableLong(rs, "ticket_id"), time(rs, "execution_started_time"),
                time(rs, "last_failure_time"), rs.getInt("retry_count"),
                nullableLong(rs, "current_handler_id"), nullableLong(rs, "reviewer_admin_id"),
                rs.getString("review_note"), rs.getInt("version"), time(rs, "requested_time"),
                time(rs, "processed_time"), time(rs, "approved_time"));
    }

    private Long nullableLong(ResultSet rs, String field) throws SQLException {
        return rs.getObject(field, Long.class);
    }
    private LocalDateTime time(ResultSet rs, String field) throws SQLException {
        var value = rs.getTimestamp(field);
        return value == null ? null : value.toLocalDateTime();
    }
    private record PaymentRow(long orderId, String provider) {}
}
