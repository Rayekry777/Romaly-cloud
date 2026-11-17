package com.roamly.merchant.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.merchant.entity.MerchantApplication;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.time.LocalDateTime;
import java.util.List;

/** 商户入驻申请数据访问接口。 */
public interface MerchantApplicationMapper extends BaseMapper<MerchantApplication> {
    /** 按游客账号锁定唯一申请，供提交事务串行决策。 */
    @Select("SELECT * FROM merchant_application WHERE merchant_account_id=#{accountId} FOR UPDATE")
    MerchantApplication selectByAccountForUpdate(@Param("accountId") Long accountId);

    /** 按申请 ID 加锁读取，供审核事务取得唯一决定权。 */
    @Select("SELECT * FROM merchant_application WHERE id=#{applicationId} FOR UPDATE")
    MerchantApplication selectByIdForUpdate(@Param("applicationId") Long applicationId);

    /** 以管理端筛选规则统计merchant自有申请。 */
    @Select("""
        <script>
        SELECT COUNT(*) FROM merchant_application
        <where>
          <if test="status != null">AND status=#{status}</if>
          <if test="cityCode != null">AND city_code=#{cityCode}</if>
          <if test="shopTypeId != null">AND shop_type_id IN
            (SELECT id FROM shop_type WHERE id=#{shopTypeId} OR parent_id=#{shopTypeId})</if>
          <if test="phone != null">AND contact_phone=#{phone}</if>
          <if test="submittedFrom != null">AND submitted_at &gt;= #{submittedFrom}</if>
          <if test="submittedTo != null">AND submitted_at &lt;= #{submittedTo}</if>
        </where>
        </script>
        """)
    long countForAdmin(@Param("status") String status,@Param("cityCode") String cityCode,
        @Param("shopTypeId") Long shopTypeId,@Param("phone") String phone,
        @Param("submittedFrom") LocalDateTime submittedFrom,@Param("submittedTo") LocalDateTime submittedTo);

    /** 以提交时间和ID倒序分页读取merchant自有申请。 */
    @Select("""
        <script>
        SELECT * FROM merchant_application
        <where>
          <if test="status != null">AND status=#{status}</if>
          <if test="cityCode != null">AND city_code=#{cityCode}</if>
          <if test="shopTypeId != null">AND shop_type_id IN
            (SELECT id FROM shop_type WHERE id=#{shopTypeId} OR parent_id=#{shopTypeId})</if>
          <if test="phone != null">AND contact_phone=#{phone}</if>
          <if test="submittedFrom != null">AND submitted_at &gt;= #{submittedFrom}</if>
          <if test="submittedTo != null">AND submitted_at &lt;= #{submittedTo}</if>
        </where>
        ORDER BY submitted_at DESC,id DESC LIMIT #{offset},#{size}
        </script>
        """)
    List<MerchantApplication> selectForAdmin(@Param("status") String status,@Param("cityCode") String cityCode,
        @Param("shopTypeId") Long shopTypeId,@Param("phone") String phone,
        @Param("submittedFrom") LocalDateTime submittedFrom,@Param("submittedTo") LocalDateTime submittedTo,
        @Param("offset") long offset,@Param("size") int size);
}
