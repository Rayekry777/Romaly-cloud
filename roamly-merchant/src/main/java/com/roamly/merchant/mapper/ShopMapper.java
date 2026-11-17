package com.roamly.merchant.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.merchant.entity.Shop;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** Merchant-owned shop access used by authentication and operating gates. */
public interface ShopMapper extends BaseMapper<Shop> {
    @Select("SELECT * FROM shop WHERE id=#{shopId} FOR UPDATE")
    Shop selectByIdForUpdate(@Param("shopId") Long shopId);

    /** 根据正常点评事实重算十分制评分和点评数。 */
    @Update("""
        UPDATE shop SET comments=(SELECT COUNT(*) FROM shop_review WHERE shop_id=#{shopId} AND status=0),
          score=COALESCE((SELECT ROUND(AVG(score)*10) FROM shop_review WHERE shop_id=#{shopId} AND status=0),0),
          discovery_version=discovery_version+1
        WHERE id=#{shopId}
        """)
    int recalculateReviewSummary(@Param("shopId") Long shopId);

    /** 以管理端门店筛选规则统计merchant自有门店。 */
    @Select("""
        <script>
        SELECT COUNT(*) FROM shop s
        <where>
          <if test="status != null">AND s.status=#{status}</if>
          <if test="cityCode != null">AND s.city_code=#{cityCode}</if>
          <if test="shopTypeId != null">AND s.type_id IN
            (SELECT id FROM shop_type WHERE id=#{shopTypeId} OR parent_id=#{shopTypeId})</if>
          <if test="keyword != null">AND (s.name LIKE CONCAT('%',#{keyword},'%') OR EXISTS
            (SELECT 1 FROM merchant_account ma WHERE ma.shop_id=s.id
             AND (ma.nickname LIKE CONCAT('%',#{keyword},'%') OR ma.phone LIKE CONCAT('%',#{keyword},'%'))))</if>
        </where>
        </script>
        """)
    long countForAdmin(@Param("status") String status,@Param("cityCode") String cityCode,
        @Param("shopTypeId") Long shopTypeId,@Param("keyword") String keyword);

    /** 以更新时间和ID倒序分页读取merchant自有门店。 */
    @Select("""
        <script>
        SELECT s.* FROM shop s
        <where>
          <if test="status != null">AND s.status=#{status}</if>
          <if test="cityCode != null">AND s.city_code=#{cityCode}</if>
          <if test="shopTypeId != null">AND s.type_id IN
            (SELECT id FROM shop_type WHERE id=#{shopTypeId} OR parent_id=#{shopTypeId})</if>
          <if test="keyword != null">AND (s.name LIKE CONCAT('%',#{keyword},'%') OR EXISTS
            (SELECT 1 FROM merchant_account ma WHERE ma.shop_id=s.id
             AND (ma.nickname LIKE CONCAT('%',#{keyword},'%') OR ma.phone LIKE CONCAT('%',#{keyword},'%'))))</if>
        </where>
        ORDER BY s.update_time DESC,s.id DESC LIMIT #{offset},#{size}
        </script>
        """)
    List<Shop> selectForAdmin(@Param("status") String status,@Param("cityCode") String cityCode,
        @Param("shopTypeId") Long shopTypeId,@Param("keyword") String keyword,
        @Param("offset") long offset,@Param("size") int size);
}
