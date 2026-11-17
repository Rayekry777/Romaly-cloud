package com.roamly.trade.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 从trade自有订单表读取商品订单存在性。 */
public interface ProductOrderFactMapper {
    /** 返回指定商品是否至少已有一笔订单。 */
    @Select("SELECT EXISTS(SELECT 1 FROM voucher_order WHERE product_id=#{productId} LIMIT 1)")
    boolean existsByProductId(@Param("productId") Long productId);
}
