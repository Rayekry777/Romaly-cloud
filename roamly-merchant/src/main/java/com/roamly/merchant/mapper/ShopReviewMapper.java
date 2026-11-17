package com.roamly.merchant.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.merchant.entity.ShopReview;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** merchant自有点评事实访问，只操作roamly_merchant。 */
public interface ShopReviewMapper extends BaseMapper<ShopReview> {
    /** 按门店和消费者读取终身唯一点评。 */
    @Select("SELECT * FROM shop_review WHERE shop_id=#{shopId} AND user_id=#{userId} LIMIT 1")
    ShopReview selectByShopAndUser(@Param("shopId") Long shopId, @Param("userId") Long userId);

    /** 加锁读取点评，串行更新和删除状态机。 */
    @Select("SELECT * FROM shop_review WHERE shop_id=#{shopId} AND user_id=#{userId} LIMIT 1 FOR UPDATE")
    ShopReview selectByShopAndUserForUpdate(@Param("shopId") Long shopId, @Param("userId") Long userId);

    /** 统计公开正常点评。 */
    @Select("SELECT COUNT(*) FROM shop_review WHERE shop_id=#{shopId} AND status=0")
    long countNormal(@Param("shopId") Long shopId);

    /** 排序后分页读取正常点评，评分相同时继续按创建时间和ID倒序。 */
    @Select("""
        <script>
        SELECT * FROM shop_review WHERE shop_id=#{shopId} AND status=0
        <choose>
          <when test="sort == 'HIGHEST_SCORE'">ORDER BY score DESC,create_time DESC,id DESC</when>
          <otherwise>ORDER BY create_time DESC,id DESC</otherwise>
        </choose>
        LIMIT #{offset},#{size}
        </script>
        """)
    List<ShopReview> selectNormalPage(@Param("shopId") Long shopId, @Param("sort") String sort,
            @Param("offset") long offset, @Param("size") int size);

    /** 使用预分配全局Long ID写入点评，避免远程媒体准备后无法确定聚合ID。 */
    @Insert("""
        INSERT INTO shop_review(id,shop_id,user_id,verified_user_voucher_id,score,content,status)
        VALUES(#{id},#{shopId},#{userId},#{verifiedUserVoucherId},#{score},#{content},0)
        """)
    int insertExplicit(ShopReview review);

    /** 只允许正常点评完整替换评分和正文。 */
    @Update("""
        UPDATE shop_review SET score=#{score},content=#{content},update_time=CURRENT_TIMESTAMP
        WHERE id=#{id} AND shop_id=#{shopId} AND user_id=#{userId} AND status=0
        """)
    int updateNormal(@Param("id") Long id, @Param("shopId") Long shopId,
            @Param("userId") Long userId, @Param("score") Integer score, @Param("content") String content);

    /** 逻辑删除并显式清空正文，修复单体非空更新策略遗留内容的问题。 */
    @Update("""
        UPDATE shop_review SET status=2,content=NULL,update_time=CURRENT_TIMESTAMP
        WHERE id=#{id} AND shop_id=#{shopId} AND user_id=#{userId} AND status=0
        """)
    int deleteNormal(@Param("id") Long id, @Param("shopId") Long shopId, @Param("userId") Long userId);
}
