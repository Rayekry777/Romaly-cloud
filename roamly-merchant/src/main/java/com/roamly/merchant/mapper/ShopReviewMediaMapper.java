package com.roamly.merchant.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.merchant.entity.ShopReviewMedia;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** merchant点评与platform媒体ID的有序逻辑关系访问。 */
public interface ShopReviewMediaMapper extends BaseMapper<ShopReviewMedia> {
    /** 读取一个点评的当前媒体ID顺序。 */
    @Select("SELECT * FROM shop_review_media WHERE review_id=#{reviewId} ORDER BY sort,id")
    List<ShopReviewMedia> selectByReview(@Param("reviewId") Long reviewId);

    /** 批量读取一页点评媒体关系。 */
    @Select("""
        <script>
        SELECT * FROM shop_review_media WHERE review_id IN
        <foreach collection="reviewIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        ORDER BY review_id,sort,id
        </script>
        """)
    List<ShopReviewMedia> selectByReviews(@Param("reviewIds") List<Long> reviewIds);

    /** 写入单个有序关系。 */
    @Insert("INSERT INTO shop_review_media(review_id,media_asset_id,sort) VALUES(#{reviewId},#{mediaAssetId},#{sort})")
    int insertRelation(ShopReviewMedia relation);

    /** 完整替换前删除旧关系。 */
    @Delete("DELETE FROM shop_review_media WHERE review_id=#{reviewId}")
    int deleteByReview(@Param("reviewId") Long reviewId);
}
