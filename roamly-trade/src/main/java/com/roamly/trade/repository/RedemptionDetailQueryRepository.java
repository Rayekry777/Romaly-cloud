package com.roamly.trade.repository;

import com.roamly.trade.vo.RedemptionIncomeBreakdownVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 核销查询仅读取trade历史与当前券状态；资金事实由finance提供。 */
@Repository
public class RedemptionDetailQueryRepository {
    static final String COLUMNS = """
            id,voucher_id,order_id,product_id,shop_id,merchant_account_id,status,use_count,
            product_title,product_cover,shop_name,operator_name,redemption_method,merchant_note,
            COALESCE(sale_amount,0) sale_amount,COALESCE(merchant_subsidy_amount,0) merchant_subsidy_amount,
            COALESCE(platform_discount_amount,0) platform_discount_amount,COALESCE(customer_paid_amount,0) customer_paid_amount,
            COALESCE(service_fee_base_amount,0) service_fee_base_amount,COALESCE(service_fee_rate_bps,0) service_fee_rate_bps,
            COALESCE(service_fee_amount,0) service_fee_amount,COALESCE(estimated_income_amount,0) estimated_income_amount,
            redeemed_time,reversed_time,reversal_reason
            """;
    private final JdbcTemplate jdbc;
    public RedemptionDetailQueryRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 商户范围在SQL中强制限定；只有已授权管理服务传null查询全域。 */
    public RedemptionRow find(Long id,Long shopId) {
        Object[] args = shopId==null ? new Object[]{id} : new Object[]{id,shopId};
        return jdbc.query("SELECT "+COLUMNS+" FROM voucher_redemption WHERE id=?"+(shopId==null?"":" AND shop_id=?"),
                (row,index) -> snapshot(row),args).stream().findFirst().orElse(null);
    }

    /** 返回券当前剩余次数与券码，缺失保留空展示；不触发过期更新。 */
    public VoucherRow voucher(String id) {
        if (id==null) return null;
        return jdbc.query("SELECT order_id,voucher_code,remaining_use_count,status FROM user_voucher WHERE id=?",
                (row,index) -> new VoucherRow(row.getString("order_id"),row.getString("voucher_code"),
                        row.getObject("remaining_use_count",Integer.class),row.getString("status")),id).stream().findFirst().orElse(null);
    }

    /** 返回订单历史来源与时间，不补全用户或当前商品信息。 */
    public OrderRow order(String id) {
        if (id==null) return null;
        return jdbc.query("SELECT order_source,deal_channel,promoter_role,promoter_name,content_address,create_time,pay_time FROM voucher_order WHERE id=?",
                (row,index) -> new OrderRow(row.getString("order_source"),row.getString("deal_channel"),row.getString("promoter_role"),
                        row.getString("promoter_name"),row.getString("content_address"),time(row,"create_time"),time(row,"pay_time")),id)
                .stream().findFirst().orElse(null);
    }
    static RedemptionRow snapshot(ResultSet row) throws SQLException {
        return new RedemptionRow(row.getString("id"),row.getString("voucher_id"),row.getString("order_id"),row.getString("product_id"),
                row.getString("shop_id"),row.getString("merchant_account_id"),row.getString("status"),row.getObject("use_count",Integer.class),
                row.getString("product_title"),row.getString("product_cover"),row.getString("shop_name"),row.getString("operator_name"),
                row.getString("redemption_method"),row.getString("merchant_note"),new RedemptionIncomeBreakdownVO(row.getLong("sale_amount"),
                row.getLong("merchant_subsidy_amount"),row.getLong("platform_discount_amount"),row.getLong("customer_paid_amount"),
                row.getLong("service_fee_base_amount"),row.getInt("service_fee_rate_bps"),row.getLong("service_fee_amount"),row.getLong("estimated_income_amount")),
                time(row,"redeemed_time"),time(row,"reversed_time"),row.getString("reversal_reason"));
    }
    private static LocalDateTime time(ResultSet row,String column) throws SQLException {
        var value = row.getTimestamp(column); return value==null?null:value.toLocalDateTime();
    }
    /** 核销历史展示事实，独立于确认核销固定一次的写入返回模型。 */
    public record RedemptionRow(String id,String voucherId,String orderId,String productId,String shopId,String operatorId,String status,
            Integer useCount,String productTitle,String productCover,String shopName,String operatorName,String method,String merchantNote,
            RedemptionIncomeBreakdownVO income,LocalDateTime redeemedTime,LocalDateTime reversedTime,String reversalReason) {}
    /** 券展示字段，允许历史关联缺失。 */
    public record VoucherRow(String orderId,String code,Integer remaining,String status) {}
    /** 订单历史来源与时间。 */
    public record OrderRow(String orderSource,String dealChannel,String promoterRole,String promoterName,String contentAddress,
            LocalDateTime orderTime,LocalDateTime paidTime) {}
}
