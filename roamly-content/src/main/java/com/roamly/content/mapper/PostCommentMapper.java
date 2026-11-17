package com.roamly.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.content.entity.PostComment;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** Provides locked comment reads and atomic redundant counter updates. */
@Mapper
public interface PostCommentMapper extends BaseMapper<PostComment> {
    String HOT_SCORE_SQL = "(FLOOR(UNIX_TIMESTAMP(create_time) / 3600) + liked_count * 1000 "
            + "+ reply_count * 2000 + author_replied * 3000)";

    /** Reads visible roots plus deleted roots that still anchor visible replies. */
    @Select("<script>SELECT c.* FROM post_comment c WHERE c.post_id = #{postId} "
            + "AND (c.status = 0 OR (c.status = 1 AND EXISTS "
            + "(SELECT 1 FROM post_comment r WHERE r.root_id = c.id AND r.status = 0))) "
            + "AND c.root_id IS NULL "
            + "<if test='sort == \"HOT\"'>AND (#{cursor} IS NULL OR " + HOT_SCORE_SQL + " &lt;= #{cursor}) "
            + "ORDER BY " + HOT_SCORE_SQL + " DESC, c.create_time DESC, c.id DESC</if>"
            + "<if test='sort == \"LATEST\"'>AND (#{cursorTime} IS NULL OR c.create_time &lt;= #{cursorTime}) "
            + "ORDER BY c.create_time DESC, c.id DESC</if> LIMIT #{offset}, #{limit}</script>")
    List<PostComment> selectRoots(@Param("postId") Long postId, @Param("sort") String sort,
            @Param("cursor") Long cursor, @Param("cursorTime") LocalDateTime cursorTime,
            @Param("offset") int offset, @Param("limit") int limit);

    /** Reads all visible replies for root previews in deterministic order. */
    @Select("<script>SELECT c.* FROM post_comment c WHERE c.root_id IN "
            + "<foreach collection='rootIds' item='id' open='(' separator=',' close=')'>#{id}</foreach> "
            + "AND c.status = 0 ORDER BY c.root_id ASC, c.create_time ASC, c.id ASC</script>")
    List<PostComment> selectRepliesByRoots(@Param("rootIds") List<Long> rootIds);

    /** Reads one forward page of visible replies. */
    @Select("SELECT * FROM post_comment WHERE root_id = #{rootId} AND status = 0 "
            + "AND (#{cursorTime} IS NULL OR create_time >= #{cursorTime}) "
            + "ORDER BY create_time ASC, id ASC LIMIT #{offset}, #{limit}")
    List<PostComment> selectReplies(@Param("rootId") Long rootId,
            @Param("cursorTime") LocalDateTime cursorTime, @Param("offset") int offset,
            @Param("limit") int limit);

    /** Increments the count only while the comment remains normal. */
    @Update("UPDATE post_comment SET liked_count = liked_count + 1 WHERE id = #{commentId} AND status = 0")
    int incrementLikedCount(@Param("commentId") Long commentId);

    /** Decrements the count only while the comment remains normal and never below zero. */
    @Update("UPDATE post_comment SET liked_count = GREATEST(liked_count - 1, 0) "
            + "WHERE id = #{commentId} AND status = 0")
    int decrementLikedCount(@Param("commentId") Long commentId);

    /** Increments the number of visible replies under a normal root. */
    @Update("UPDATE post_comment SET reply_count = reply_count + 1 WHERE id = #{rootId} AND status = 0")
    int incrementReplyCount(@Param("rootId") Long rootId);

    /** Decrements the visible reply count without allowing a negative value. */
    @Update("UPDATE post_comment SET reply_count = GREATEST(reply_count - 1, 0) "
            + "WHERE id = #{rootId} AND status = 0")
    int decrementReplyCount(@Param("rootId") Long rootId);

    /** Marks that the post author has participated in this discussion. */
    @Update("UPDATE post_comment SET author_replied = 1 WHERE id = #{rootId} AND status = 0")
    int markAuthorReplied(@Param("rootId") Long rootId);

    /** Counts visible replies written by the owning post author. */
    @Select("SELECT COUNT(*) FROM post_comment r JOIN post p ON p.id = r.post_id "
            + "WHERE r.root_id = #{rootId} AND r.status = 0 AND r.user_id = p.user_id")
    int countPostAuthorReplies(@Param("rootId") Long rootId);

    /** Stores the author participation flag while the already locked root remains normal. */
    @Update("UPDATE post_comment SET author_replied = #{value} WHERE id = #{rootId} AND status = 0")
    int setAuthorReplied(@Param("rootId") Long rootId, @Param("value") int value);

    /** Logically deletes a normal comment and clears its content. */
    @Update("UPDATE post_comment SET status = 1, content = NULL WHERE id = #{commentId} AND status = 0")
    int markDeleted(@Param("commentId") Long commentId);
}
