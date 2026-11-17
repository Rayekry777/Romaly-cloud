package com.roamly.trade.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 从trade自有用户券事实读取最近真实核销凭证。 */
public interface ConsumptionEligibilityMapper {
    /** 返回用户在门店最近一张已核销券ID；不存在时返回空。 */
    @Select("SELECT id FROM user_voucher WHERE user_id=#{userId} AND shop_id=#{shopId} "
        + "AND status='USED' ORDER BY use_time DESC,id DESC LIMIT 1")
    Long latestRedeemedVoucherId(@Param("userId") Long userId,@Param("shopId") Long shopId);
}
