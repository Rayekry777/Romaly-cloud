package com.roamly.trade;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 只访问trade自有voucher_order的创建与幂等查询。 */
@Mapper
public interface VoucherOrderMapper {
    /** 正式下单保持单体口径：除已取消订单外都继续占用限购数量。 */
    @Select("""
            SELECT COALESCE(SUM(quantity),0) FROM voucher_order
            WHERE user_id=#{userId} AND product_id=#{productId} AND status!='CANCELED'
            """)
    long sumNonCanceledQuantity(@Param("userId") Long userId, @Param("productId") Long productId);

    @Select("""
            SELECT id,user_id,product_id,shop_id,product_title,quantity,unit_price,total_amount,
              merchant_subsidy_amount,platform_discount_amount,pay_amount,order_source,deal_channel,
              status,after_sale_status,payment_expire_time,idempotency_key,request_fingerprint,
              create_time,pay_time,update_time,NULL AS product_type,NULL AS cover_media_id
            FROM voucher_order WHERE user_id=#{userId} AND idempotency_key=#{key}
            """)
    VoucherOrderSnapshot findByUserAndIdempotencyKey(
            @Param("userId") Long userId, @Param("key") String key);

    @Insert("""
            INSERT INTO voucher_order(id,user_id,product_id,shop_id,product_title,unit_price,quantity,
              total_amount,merchant_subsidy_amount,platform_discount_amount,pay_amount,order_source,
              deal_channel,pay_type,status,after_sale_status,payment_expire_time,idempotency_key,
              request_fingerprint,create_time,update_time)
            VALUES(#{id},#{userId},#{productId},#{shopId},#{productTitle},#{unitPrice},#{quantity},
              #{totalAmount},#{merchantSubsidyAmount},#{platformDiscountAmount},#{payAmount},
              #{orderSource},#{dealChannel},3,#{status},#{afterSaleStatus},#{paymentExpireTime},
              #{idempotencyKey},#{requestFingerprint},#{createTime},#{createTime})
            """)
    int insert(VoucherOrderSnapshot order);
}
