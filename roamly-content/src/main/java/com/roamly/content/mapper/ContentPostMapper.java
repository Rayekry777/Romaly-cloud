package com.roamly.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.content.entity.ContentPost;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** Provides atomic counter updates for content-owned posts. */
@Mapper
public interface ContentPostMapper extends BaseMapper<ContentPost> {
    /** 分区热门流使用的可复算整数分值。 */
    String HOT_SCORE_SQL = "(CAST(p.liked_count AS SIGNED) * 1000 "
            + "+ CAST(p.comment_count AS SIGNED) * 2000 "
            + "+ FLOOR(UNIX_TIMESTAMP(p.create_time) / 3600))";

    /** 推荐流在热度分值上对真实定位命中的区县做整数软加权。 */
    String RECOMMENDED_SCORE_SQL = "(" + HOT_SCORE_SQL
            + " * CASE WHEN #{districtCode} IS NOT NULL "
            + "AND p.district_code=#{districtCode} THEN 120 ELSE 100 END)";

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

    /** 按发布时间查询分区中的正常动态，并可按城市隔离。 */
    @Select("<script>SELECT p.* FROM post p WHERE p.status=0 AND p.section_id=#{sectionId} "
            + "<if test='cityCode != null'>AND p.city_code=#{cityCode} </if>"
            + "AND (#{cursorTime} IS NULL OR p.create_time &lt;= #{cursorTime}) "
            + "ORDER BY p.create_time DESC,p.id DESC LIMIT #{offset},#{limit}</script>")
    List<ContentPost> selectSectionLatest(@Param("sectionId") Long sectionId,
            @Param("cityCode") String cityCode, @Param("cursorTime") LocalDateTime cursorTime,
            @Param("offset") int offset, @Param("limit") int limit);

    /** 按固定热度分值查询分区中的正常动态，并可按城市隔离。 */
    @Select("<script>SELECT p.* FROM post p WHERE p.status=0 AND p.section_id=#{sectionId} "
            + "<if test='cityCode != null'>AND p.city_code=#{cityCode} </if>"
            + "AND (#{cursor} IS NULL OR " + HOT_SCORE_SQL + " &lt;= #{cursor}) "
            + "ORDER BY " + HOT_SCORE_SQL + " DESC,p.create_time DESC,p.id DESC "
            + "LIMIT #{offset},#{limit}</script>")
    List<ContentPost> selectSectionHot(@Param("sectionId") Long sectionId,
            @Param("cityCode") String cityCode, @Param("cursor") Long cursor,
            @Param("offset") int offset, @Param("limit") int limit);

    /** 按单体稳定顺序查询一个用户的正常动态页。 */
    @Select("SELECT * FROM post WHERE user_id=#{userId} AND status=0 "
            + "ORDER BY create_time DESC,id DESC LIMIT #{offset},#{limit}")
    List<ContentPost> selectUserPage(@Param("userId") Long userId,
            @Param("offset") long offset, @Param("limit") int limit);

    /** 按发布时间查询指定门店关联的正常探店动态。 */
    @Select("SELECT p.* FROM post p WHERE p.status=0 AND p.shop_visit=1 AND p.shop_id=#{shopId} "
            + "AND (#{cursorTime} IS NULL OR p.create_time <= #{cursorTime}) "
            + "ORDER BY p.create_time DESC,p.id DESC LIMIT #{offset},#{limit}")
    List<ContentPost> selectShopPosts(@Param("shopId") Long shopId,
            @Param("cursorTime") LocalDateTime cursorTime, @Param("offset") int offset,
            @Param("limit") int limit);

    /** 按城市查询正常动态，并只用区县上下文调整排序权重。 */
    @Select("<script>SELECT p.* FROM post p WHERE p.status=0 AND p.city_code=#{cityCode} "
            + "AND (#{cursor} IS NULL OR " + RECOMMENDED_SCORE_SQL + " &lt;= #{cursor}) "
            + "ORDER BY " + RECOMMENDED_SCORE_SQL + " DESC,p.create_time DESC,p.id DESC "
            + "LIMIT #{offset},#{limit}</script>")
    List<ContentPost> selectRecommended(@Param("cityCode") String cityCode,
            @Param("districtCode") String districtCode, @Param("cursor") Long cursor,
            @Param("offset") int offset, @Param("limit") int limit);

    /** 按发布时间查询当前消费者所关注作者的正常动态。 */
    @Select("SELECT p.* FROM post p WHERE p.status=0 "
            + "AND EXISTS (SELECT 1 FROM follow f WHERE f.user_id=#{userId} "
            + "AND f.follow_user_id=p.user_id) "
            + "AND (#{cursorTime} IS NULL OR p.create_time <= #{cursorTime}) "
            + "ORDER BY p.create_time DESC,p.id DESC LIMIT #{offset},#{limit}")
    List<ContentPost> selectFollowing(@Param("userId") Long userId,
            @Param("cursorTime") LocalDateTime cursorTime, @Param("offset") int offset,
            @Param("limit") int limit);
}
