package com.roamly.trade.mapper;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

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

    /** 按订单和消费者读取支付准备所需的最小权威快照。 */
    @Select("""
            SELECT id,user_id,product_id,shop_id,product_title,quantity,unit_price,total_amount,
              merchant_subsidy_amount,platform_discount_amount,pay_amount,order_source,deal_channel,
              status,after_sale_status,payment_expire_time,idempotency_key,request_fingerprint,
              create_time,pay_time,update_time,NULL AS product_type,NULL AS cover_media_id
            FROM voucher_order WHERE id=#{id} AND user_id=#{userId}
            """)
    VoucherOrderSnapshot findOwnedById(@Param("id") Long id, @Param("userId") Long userId);

    /** 锁定所属订单，串行裁决支付、关单和不同幂等键的并发请求。 */
    @Select("""
            SELECT id,user_id,product_id,shop_id,product_title,quantity,unit_price,total_amount,
              merchant_subsidy_amount,platform_discount_amount,pay_amount,order_source,deal_channel,
              status,after_sale_status,payment_expire_time,idempotency_key,request_fingerprint,
              create_time,pay_time,update_time,NULL AS product_type,NULL AS cover_media_id
            FROM voucher_order WHERE id=#{id} AND user_id=#{userId} FOR UPDATE
            """)
    VoucherOrderSnapshot findOwnedForUpdate(@Param("id") Long id, @Param("userId") Long userId);

    /** 只有待支付订单能原子推进为已支付。 */
    @Update("""
            UPDATE voucher_order SET status='PAID',pay_time=#{paidTime},update_time=#{paidTime}
            WHERE id=#{id} AND status='PENDING_PAYMENT'
            """)
    int markPaid(@Param("id") Long id, @Param("paidTime") LocalDateTime paidTime);

    /** 主动取消不限制到期时间；归属与待支付条件同时参与最终更新。 */
    @Update("""
            UPDATE voucher_order SET status='CANCELED',update_time=#{now}
            WHERE id=#{id} AND user_id=#{userId} AND status='PENDING_PAYMENT'
            """)
    int cancelIfPending(@Param("id") Long id, @Param("userId") Long userId,
            @Param("now") LocalDateTime now);

    /** Reads one order from the trade authority database for delayed-close handling. */
    @Select("""
            SELECT id,user_id,product_id,shop_id,product_title,quantity,unit_price,total_amount,
              merchant_subsidy_amount,platform_discount_amount,pay_amount,order_source,deal_channel,
              status,after_sale_status,payment_expire_time,idempotency_key,request_fingerprint,
              create_time,pay_time,update_time,NULL AS product_type,NULL AS cover_media_id
            FROM voucher_order WHERE id=#{id}
            """)
    VoucherOrderSnapshot findById(@Param("id") Long id);

    /** 有限读取已经到达支付截止时间的待支付订单。 */
    @Select("""
            SELECT id,user_id,product_id,shop_id,product_title,quantity,unit_price,total_amount,
              merchant_subsidy_amount,platform_discount_amount,pay_amount,order_source,deal_channel,
              status,after_sale_status,payment_expire_time,idempotency_key,request_fingerprint,
              create_time,pay_time,update_time,NULL AS product_type,NULL AS cover_media_id
            FROM voucher_order
            WHERE status='PENDING_PAYMENT' AND payment_expire_time IS NOT NULL
              AND payment_expire_time<=#{now}
            ORDER BY payment_expire_time,id
            LIMIT #{limit}
            """)
    List<VoucherOrderSnapshot> findExpiredPending(
            @Param("now") LocalDateTime now, @Param("limit") int limit);

    /** 支付与关单竞态时只允许仍处于待支付且已过期的一方推进状态。 */
    @Update("""
            UPDATE voucher_order SET status='CANCELED',update_time=#{now}
            WHERE id=#{id} AND status='PENDING_PAYMENT'
              AND payment_expire_time IS NOT NULL AND payment_expire_time<=#{now}
            """)
    int closeIfExpired(@Param("id") Long id, @Param("now") LocalDateTime now);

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
