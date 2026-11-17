package com.roamly.trade.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 从trade自有订单和用户券事实汇总当前限购占用量。 */
public interface VoucherOrderConfirmationMapper {
    /** 汇总待支付或已支付且未过期、未退款的购买数量。 */
    @Select("SELECT COALESCE(SUM(quantity), 0) FROM voucher_order o "
            + "WHERE o.user_id=#{userId} AND o.product_id=#{productId} "
            + "AND o.status != 'CANCELED' AND o.status IN ('PENDING_PAYMENT','PAID') "
            + "AND NOT EXISTS (SELECT 1 FROM user_voucher v WHERE v.order_id=o.id "
            + "AND v.status IN ('EXPIRED','REFUNDED'))")
    long sumActivePurchaseQuantity(@Param("userId") Long userId, @Param("productId") Long productId);
}
