package com.roamly.trade.repository;

import com.roamly.trade.vo.RedemptionIncomeBreakdownVO;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 核销收入只读trade已冻结快照，所有查询同时限定核销ID与门店范围。 */
@Repository
public class MerchantRedemptionIncomeRepository {
    private final JdbcTemplate jdbc;
    public MerchantRedemptionIncomeRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 缺失或跨店统一返回空，保留撤销记录原金额，不读取当前商品或资金状态。 */
    public RedemptionIncomeBreakdownVO find(Long id, Long shopId) {
        return jdbc.query("""
                SELECT COALESCE(sale_amount,0) sale_amount,COALESCE(merchant_subsidy_amount,0) merchant_subsidy_amount,
                       COALESCE(platform_discount_amount,0) platform_discount_amount,COALESCE(customer_paid_amount,0) customer_paid_amount,
                       COALESCE(service_fee_base_amount,0) service_fee_base_amount,COALESCE(service_fee_rate_bps,0) service_fee_rate_bps,
                       COALESCE(service_fee_amount,0) service_fee_amount,COALESCE(estimated_income_amount,0) estimated_income_amount
                FROM voucher_redemption WHERE id=? AND shop_id=?
                """, (row, index) -> new RedemptionIncomeBreakdownVO(row.getLong("sale_amount"),
                row.getLong("merchant_subsidy_amount"),row.getLong("platform_discount_amount"),row.getLong("customer_paid_amount"),
                row.getLong("service_fee_base_amount"),row.getInt("service_fee_rate_bps"),row.getLong("service_fee_amount"),
                row.getLong("estimated_income_amount")),id,shopId).stream().findFirst().orElse(null);
    }
}
