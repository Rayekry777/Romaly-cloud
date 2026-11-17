package com.roamly.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.content.entity.PostCommentLike;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** Persists unique consumer-to-comment like facts. */
@Mapper
public interface PostCommentLikeMapper extends BaseMapper<PostCommentLike> {
    /** Inserts once under the existing comment/user unique key. */
    @Insert("INSERT IGNORE INTO post_comment_like (comment_id, user_id) VALUES (#{commentId}, #{userId})")
    int insertIgnore(@Param("commentId") Long commentId, @Param("userId") Long userId);

    /** Deletes only the current consumer's relation. */
    @Delete("DELETE FROM post_comment_like WHERE comment_id = #{commentId} AND user_id = #{userId}")
    int deleteByCommentAndUser(@Param("commentId") Long commentId, @Param("userId") Long userId);
}
