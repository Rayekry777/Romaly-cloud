package com.ray.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ray.entity.PostComment;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** Provides locked comment reads and atomic redundant counter updates. */
@Mapper
public interface PostCommentMapper extends BaseMapper<PostComment> {
    /** Increments the count only while the comment remains normal. */
    @Update("UPDATE post_comment SET liked_count = liked_count + 1 WHERE id = #{commentId} AND status = 0")
    int incrementLikedCount(@Param("commentId") Long commentId);

    /** Decrements the count only while the comment remains normal and never below zero. */
    @Update("UPDATE post_comment SET liked_count = GREATEST(liked_count - 1, 0) "
            + "WHERE id = #{commentId} AND status = 0")
    int decrementLikedCount(@Param("commentId") Long commentId);
}
