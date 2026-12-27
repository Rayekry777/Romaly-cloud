package com.roamly.identity.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.*;

/** 只汇总因本次收紧新退出窗口的表达与行为证据，不触碰消费事实、本人设置和收藏关系。 */
@Repository
@RequiredArgsConstructor
public class AgentRetentionRepository {
    private static final String PREFERENCES = """
            source='SPEECH' AND preference_value IS NOT NULL AND updated_at>? AND updated_at<=?
            """;
    private static final String SIGNALS = """
            source IN ('VIEW','FAVORITE') AND feature_key IS NOT NULL AND expires_at>? AND occurred_at>? AND occurred_at<=?
            """;
    private static final String AFFECTED = " FROM (SELECT user_id,1 AS pref,0 AS signal_count FROM user_agent_preference WHERE "
            + PREFERENCES + " UNION ALL SELECT user_id,0 AS pref,1 AS signal_count FROM user_agent_signal WHERE "
            + SIGNALS + ") impacted";
    private final JdbcTemplate jdbc;
    private final AgentMemoryRepository memory;

    /** 固定预览时刻与日数，批次重跑也不会扩大时间范围。 */
    public record Window(int previousDays, int retentionDays, long at) {
        public Window {
            if (previousDays > 365 || retentionDays < 1 || previousDays <= retentionDays || at <= 0)
                throw new IllegalArgumentException("Invalid retention window");
        }

        long previous() { return at - Duration.ofDays(previousDays).toMillis(); }
        long cutoff() { return at - Duration.ofDays(retentionDays).toMillis(); }

        Object[] arguments() { return new Object[]{previous(), cutoff(), at, previous(), cutoff()}; }
    }

    /** 返回去重用户数及两类证据的条数，绝不返回用户 ID 或偏好内容。 */
    public Map<String, Long> preview(Window window) {
        return jdbc.queryForObject("SELECT COUNT(DISTINCT user_id),SUM(pref),SUM(signal_count)" + AFFECTED,
                (row, index) -> Map.of("affectedUsers", row.getLong(1), "affectedPreferences", row.getLong(2),
                        "affectedSignals", row.getLong(3)), window.arguments());
    }

    /** 仅由独立维护入口调用。每个用户单独加锁重验范围，保留防回填水位与去重标识。 */
    public int clearBatch(Window window) {
        var users = jdbc.queryForList("SELECT DISTINCT user_id" + AFFECTED + " ORDER BY user_id LIMIT 100",
                Long.class, window.arguments());
        int count = 0;
        for (Long uid : users) {
            count += memory.locked(uid, state -> {
                int preferences = jdbc.update("UPDATE user_agent_preference SET preference_value=NULL,source='REMOVED',"
                                + "revision=?,forget_before=GREATEST(forget_before,?) WHERE user_id=? AND " + PREFERENCES,
                        state.version() + 1, window.cutoff(), uid, window.previous(), window.cutoff());
                int signals = jdbc.update("UPDATE user_agent_signal SET feature_key=NULL WHERE user_id=? AND " + SIGNALS,
                        uid, window.at(), window.previous(), window.cutoff());
                if (preferences + signals > 0) memory.advance(uid, state, state.enabled(), state.cutoff());
                return preferences + signals;
            });
        }
        return count;
    }
}
