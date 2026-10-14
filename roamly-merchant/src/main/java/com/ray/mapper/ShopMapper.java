package com.ray.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ray.entity.Shop;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Merchant-owned shop access used by authentication and operating gates. */
public interface ShopMapper extends BaseMapper<Shop> {
    @Select("SELECT * FROM shop WHERE id=#{shopId} FOR UPDATE")
    Shop selectByIdForUpdate(@Param("shopId") Long shopId);
}
