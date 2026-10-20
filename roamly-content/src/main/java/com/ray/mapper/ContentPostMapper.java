package com.ray.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ray.entity.ContentPost;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** Provides atomic counter updates for content-owned posts. */
@Mapper
public interface ContentPostMapper extends BaseMapper<ContentPost> {
    /** Increments the redundant count only while the post remains visible. */
    @Update("UPDATE post SET liked_count = liked_count + 1 WHERE id = #{postId} AND status = 0")
    int incrementLikedCount(@Param("postId") Long postId);

    /** Decrements the redundant count without allowing a negative value. */
    @Update("UPDATE post SET liked_count = GREATEST(liked_count - 1, 0) WHERE id = #{postId} AND status = 0")
    int decrementLikedCount(@Param("postId") Long postId);

    /** Increments the visible post's redundant comment count. */
    @Update("UPDATE post SET comment_count = comment_count + 1 WHERE id = #{postId} AND status = 0")
    int incrementCommentCount(@Param("postId") Long postId);

    /** Decrements the visible post's redundant comment count without allowing a negative value. */
    @Update("UPDATE post SET comment_count = GREATEST(comment_count - 1, 0) "
            + "WHERE id = #{postId} AND status = 0")
    int decrementCommentCount(@Param("postId") Long postId);

    /** Marks one visible post deleted while preserving all historical relations. */
    @Update("UPDATE post SET status = 2 WHERE id = #{postId} AND status = 0")
    int deleteVisiblePost(@Param("postId") Long postId);

    /** 完整替换正常动态的可编辑字段。 */
    @Update("""
            UPDATE post SET section_id=#{sectionId},shop_visit=#{shopVisit},shop_id=#{shopId},
              city_code=#{cityCode},district_code=#{districtCode},location_label=#{locationLabel},
              title=#{title},content=#{content}
            WHERE id=#{postId} AND status=0
            """)
    int updateVisiblePost(@Param("postId") Long postId, @Param("sectionId") Long sectionId,
            @Param("shopVisit") int shopVisit, @Param("shopId") Long shopId,
            @Param("cityCode") String cityCode, @Param("districtCode") String districtCode,
            @Param("locationLabel") String locationLabel, @Param("title") String title,
            @Param("content") String content);
}
