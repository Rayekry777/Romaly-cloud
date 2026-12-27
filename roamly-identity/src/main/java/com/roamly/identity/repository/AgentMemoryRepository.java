package com.roamly.identity.repository;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.function.Function;

/** 串行化同一消费者的记忆变更。所有操作都在 SQL 条件中限定用户。 */
@Repository
@RequiredArgsConstructor
public class AgentMemoryRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public record State(boolean enabled, long version, long cutoff) {}

    public record Stored(String key, String value, String source, long at, long forgotten) {}

    public record Evidence(String source, String key, long at) {}

    /** 查询是否允许准备学习依据；提交时还会校验加锁后的版本。 */
    public State state(long uid) {
        return jdbc
                .query(
                        "SELECT learning_enabled,memory_version,cleared_at FROM user_agent_settings WHERE user_id=?",
                        (r, i) -> new State(r.getBoolean(1), r.getLong(2), r.getLong(3)),
                        uid)
                .stream()
                .findFirst()
                .orElse(new State(true, 0, 0));
    }

    /** 先锁定该用户设置，再检查条件和修改证据，事务内不发远程调用。 */
    public <T> T locked(long uid, Function<State, T> operation) {
        return transactions.execute(
                status -> {
                    jdbc.update(
                            "INSERT INTO user_agent_settings(user_id) VALUES (?) ON DUPLICATE KEY UPDATE user_id=user_id",
                            uid);
                    State snapshot =
                            jdbc.queryForObject(
                                    "SELECT learning_enabled,memory_version,cleared_at FROM user_agent_settings WHERE user_id=? FOR UPDATE",
                                    (r, i) ->
                                            new State(r.getBoolean(1), r.getLong(2), r.getLong(3)),
                                    uid);
                    return operation.apply(snapshot);
                });
    }

    /** 推进全局版本并保存拒收旧事件的边界。 */
    public State advance(long uid, State old, boolean enabled, long cutoff) {
        jdbc.update(
                "UPDATE user_agent_settings SET learning_enabled=?,memory_version=memory_version+1,cleared_at=? WHERE user_id=?",
                enabled,
                cutoff,
                uid);
        return new State(enabled, old.version() + 1, cutoff);
    }

    /** 读取显式偏好和单项删除时间。 */
    public List<Stored> saved(long uid) {
        return jdbc.query(
                "SELECT preference_key,preference_value,source,updated_at,forget_before FROM user_agent_preference WHERE user_id=?",
                (r, i) ->
                        new Stored(
                                r.getString(1),
                                r.getString(2),
                                r.getString(3),
                                r.getLong(4),
                                r.getLong(5)),
                uid);
    }

    /** 预定义值可更新。删除只留下最小时间标记。 */
    public void save(long uid, String key, String value, String source, long version, long at) {
        jdbc.update(
                "DELETE FROM user_agent_preference WHERE user_id=? AND preference_key=?", uid, key);
        jdbc.update(
                """
                INSERT INTO user_agent_preference
                  (user_id,preference_key,preference_value,source,revision,forget_before,updated_at)
                VALUES (?,?,?,?,?,?,?)
                """,
                uid,
                key,
                value,
                source,
                version,
                at,
                at);
    }

    /** 清除关联特征，保留短期去重键以免旧客户端重试造成回填。 */
    public void forget(long uid, String key) {
        if (key == null) {
            jdbc.update("DELETE FROM user_agent_preference WHERE user_id=?", uid);
            jdbc.update("UPDATE user_agent_signal SET feature_key=NULL WHERE user_id=?", uid);
        } else {
            jdbc.update(
                    "UPDATE user_agent_signal SET feature_key=NULL WHERE user_id=? AND feature_key=?",
                    uid,
                    key);
        }
    }

    /** 只读取未过期且仍绑定特征的依据。 */
    public List<Evidence> evidence(long uid, long now) {
        return jdbc.query(
                """
                SELECT source,feature_key,occurred_at FROM user_agent_signal
                WHERE user_id=? AND expires_at>? AND feature_key IS NOT NULL AND source IN ('VIEW','FAVORITE')
                ORDER BY occurred_at DESC, event_id LIMIT 300
                """,
                (r, i) -> new Evidence(r.getString(1), r.getString(2), r.getLong(3)),
                uid,
                now);
    }

    /** 同一会话重试不会增加浏览权重；长期表达仅保留去重标识。 */
    public boolean record(long uid, String source, String event, String key, long at, int days) {
        jdbc.update(
                "DELETE FROM user_agent_signal WHERE user_id=? AND expires_at<=?",
                uid,
                System.currentTimeMillis());
        Integer count =
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM user_agent_signal WHERE user_id=? AND source=? AND event_id=?",
                        Integer.class,
                        uid,
                        source,
                        event);
        if (count != null && count > 0) return false;
        jdbc.update(
                """
                INSERT INTO user_agent_signal(user_id,source,event_id,feature_key,occurred_at,expires_at)
                VALUES(?,?,?,?,?,?)
                """,
                uid,
                source,
                event,
                key,
                at,
                at + Duration.ofDays(days).toMillis());
        return true;
    }

    /** 按收藏时间倒序返回本人门店引用。 */
    public List<String> favorites(long uid) {
        return jdbc.query(
                "SELECT shop_id FROM user_shop_favorite WHERE user_id=? ORDER BY created_at DESC,shop_id",
                (r, i) -> r.getString(1),
                uid);
    }

    /** 收藏和取消在同一锁下幂等；取消同时撤回此次收藏的学习依据。 */
    public boolean favorite(long uid, long shop, boolean add, long now) {
        if (!add) {
            jdbc.update(
                    "DELETE FROM user_agent_signal WHERE user_id=? AND source='FAVORITE' AND event_id=?",
                    uid,
                    Long.toString(shop));
            return jdbc.update(
                            "DELETE FROM user_shop_favorite WHERE user_id=? AND shop_id=?",
                            uid,
                            shop)
                    > 0;
        }
        if (jdbc.queryForObject(
                        "SELECT COUNT(*) FROM user_shop_favorite WHERE user_id=? AND shop_id=?",
                        Integer.class,
                        uid,
                        shop)
                > 0) return false;
        jdbc.update(
                "INSERT INTO user_shop_favorite(user_id,shop_id,created_at) VALUES(?,?,?)",
                uid,
                shop,
                now);
        return true;
    }
}
