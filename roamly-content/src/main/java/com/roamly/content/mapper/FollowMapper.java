package com.roamly.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.content.entity.Follow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface FollowMapper extends BaseMapper<Follow> {
    /** Uses the content-owned relation as the authority instead of an eventually consistent cache. */
    @Select("""
            SELECT DISTINCT mine.follow_user_id
            FROM follow mine
            INNER JOIN follow theirs ON theirs.follow_user_id = mine.follow_user_id
            WHERE mine.user_id = #{currentUserId} AND theirs.user_id = #{otherUserId}
            ORDER BY mine.follow_user_id ASC
            """)
    List<Long> selectCommonFollowing(@Param("currentUserId") Long currentUserId,
                                     @Param("otherUserId") Long otherUserId);
}
