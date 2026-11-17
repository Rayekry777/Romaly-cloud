package com.roamly.trade.repository;

import com.roamly.trade.repository.RedemptionDetailQueryRepository.RedemptionRow;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只查询trade核销历史；退款和结算筛选交给finance权威批查，不跨服务库关联。 */
@Repository
public class RedemptionListQueryRepository {
    private final JdbcTemplate jdbc;

    public RedemptionListQueryRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 统计已限定门店、原始状态、时间和关键词的本库候选数量。 */
    public long count(Filter filter) {
        var query = where(filter);
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM voucher_redemption" + query.sql(),
                Long.class, query.args().toArray());
        return count == null ? 0L : count;
    }

    /** 按核销时间和ID倒序读取有限候选批次，offset保持long精度。 */
    public List<RedemptionRow> page(Filter filter, long offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Redemption candidate page out of bounds");
        }
        var query = where(filter);
        var args = new ArrayList<>(query.args());
        args.add(limit);
        args.add(offset);
        return jdbc.query("SELECT " + RedemptionDetailQueryRepository.COLUMNS
                        + " FROM voucher_redemption" + query.sql()
                        + " ORDER BY redeemed_time DESC,id DESC LIMIT ? OFFSET ?",
                (row, index) -> RedemptionDetailQueryRepository.snapshot(row), args.toArray());
    }

    /** 按原候选末行双键游标读取100条，避免批间新增或状态变化使OFFSET重复或跳过记录。 */
    public List<RedemptionRow> candidates(Filter filter, Cursor after) {
        var query = where(filter);
        var args = new ArrayList<>(query.args());
        String cursor = "";
        if (after != null) {
            cursor = " AND (redeemed_time<? OR (redeemed_time=? AND id<?))";
            args.add(after.redeemedTime());
            args.add(after.redeemedTime());
            args.add(after.id());
        }
        args.add(100);
        return jdbc.query("SELECT " + RedemptionDetailQueryRepository.COLUMNS
                        + " FROM voucher_redemption" + query.sql() + cursor
                        + " ORDER BY redeemed_time DESC,id DESC LIMIT ?",
                (row, index) -> RedemptionDetailQueryRepository.snapshot(row), args.toArray());
    }

    private Query where(Filter filter) {
        var sql = new StringBuilder(" WHERE 1=1");
        var args = new ArrayList<Object>();
        if (filter.shopId() != null) { sql.append(" AND shop_id=?"); args.add(filter.shopId()); }
        if ("REDEEMED".equals(filter.status()) || "REVERSIBLE".equals(filter.status())) {
            sql.append(" AND status=?"); args.add("SUCCEEDED");
        } else if ("REVERSED".equals(filter.status())) {
            sql.append(" AND status=?"); args.add("REVERSED");
        }
        if (filter.from() != null) { sql.append(" AND redeemed_time>=?"); args.add(filter.from()); }
        if (filter.to() != null) { sql.append(" AND redeemed_time<?"); args.add(filter.to()); }
        if (filter.keyword() != null) {
            // 沿用单体LIKE通配规则；只参数化输入，不将%和_改成字面量。
            sql.append(" AND (product_title LIKE ? OR operator_name LIKE ?");
            args.add("%" + filter.keyword() + "%"); args.add("%" + filter.keyword() + "%");
            Long orderId = positiveLong(filter.keyword());
            if (orderId != null) { sql.append(" OR order_id=?"); args.add(orderId); }
            if (filter.keyword().matches("\\d{12}")) {
                sql.append(" OR voucher_id=(SELECT id FROM user_voucher WHERE voucher_code_hmac=? LIMIT 1)");
                args.add(codeHash(filter.keyword()));
            }
            sql.append(")");
        }
        return new Query(sql.toString(), List.copyOf(args));
    }

    private static Long positiveLong(String keyword) {
        try {
            long value = Long.parseLong(keyword);
            return value > 0 ? value : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String codeHash(String keyword) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(keyword.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    /** 已校验的查询条件；null门店只用于受TRADE_READ保护的管理员查询。 */
    public record Filter(Long shopId, String status, String keyword, LocalDateTime from, LocalDateTime to) {}

    /** DDL中的核销时间和ID均非空；同一时间按ID严格递减，不把财务命中结果用作游标。 */
    public record Cursor(LocalDateTime redeemedTime, Long id) {
        public Cursor {
            Objects.requireNonNull(redeemedTime, "redeemedTime");
            if (id == null || id <= 0) throw new IllegalArgumentException("Invalid redemption cursor ID");
        }
    }
    private record Query(String sql, List<Object> args) {}
}
