package com.roamly.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.content.entity.PostLike;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Persists the unique consumer-to-post like facts. */
@Mapper
public interface PostLikeMapper extends BaseMapper<PostLike> {
    /** Inserts once under the existing post/user unique key and reports duplicate requests as zero rows. */
    @Insert("INSERT IGNORE INTO post_like (post_id, user_id) VALUES (#{postId}, #{userId})")
    int insertIgnore(@Param("postId") Long postId, @Param("userId") Long userId);

    /** Reads one deterministic page without depending on a global pagination interceptor. */
    @Select("SELECT id, post_id, user_id, create_time FROM post_like WHERE post_id = #{postId} "
            + "ORDER BY create_time ASC, id ASC LIMIT #{offset}, #{size}")
    List<PostLike> selectLikePage(@Param("postId") Long postId, @Param("offset") long offset,
                                  @Param("size") int size);
}
