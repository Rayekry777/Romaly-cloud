package com.roamly.content.repository;

import com.roamly.api.content.UserProfileCounts;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** content自有关注关系与正常动态的最小只读统计，不反向调用identity。 */
@Repository
public class ProfileCountsRepository {
    private final JdbcTemplate jdbc;
    public ProfileCountsRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    /** 同一SQL快照取得三个真实计数，不额外过滤关联账号、城市或分区。 */
    @Transactional(readOnly=true)
    public UserProfileCounts read(Long userId) {
        return jdbc.queryForObject("""
                SELECT (SELECT COUNT(*) FROM follow WHERE user_id=?) AS followee,
                       (SELECT COUNT(*) FROM follow WHERE follow_user_id=?) AS fans,
                       (SELECT COUNT(*) FROM post WHERE user_id=? AND status=0) AS post_count
                """, (rs,row) -> new UserProfileCounts(userId.toString(),rs.getLong("followee"),rs.getLong("fans"),rs.getLong("post_count")),
                userId,userId,userId);
    }
}
