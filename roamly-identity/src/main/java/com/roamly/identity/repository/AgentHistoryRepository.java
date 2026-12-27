package com.roamly.identity.repository;

import com.roamly.api.identity.AgentHistory.*;
import com.roamly.identity.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 所有会话变更在服务事务内先锁定归属行，再写对应的消息。 */
@Repository
@RequiredArgsConstructor
public class AgentHistoryRepository {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate db;

    public record Header(String id, long user, String city, String title, long revision, String active,
                         long generation, long created, long updated, long expires) {
        /** 仅公开本人列表所需字段。 */
        public Conversation view() {
            return new Conversation(id, city, title, revision, iso(created), iso(updated), iso(expires), active);
        }
    }

    public record Row(String id, String turn, String role, long ordinal, String status, Content content,
                      long seq, long created, long updated) {
        /** 不向客户端返回用来跨端恢复的私有条件。 */
        public HistoryMessage view() {
            return new HistoryMessage(id, turn, role, ordinal, status, content.text(), content.cards(), iso(created));
        }
    }

    private static String iso(long value) { return Instant.ofEpochMilli(value).toString(); }

    private static String encode(Content content) {
        try {
            return JSON.writeValueAsString(content);
        } catch (Exception invalid) {
            throw BusinessException.badRequest("INVALID_MESSAGE", "无法保存该消息");
        }
    }

    private Header header(ResultSet rs, int index) throws SQLException {
        return new Header(rs.getString("conversation_id"), rs.getLong("user_id"), rs.getString("city_code"),
                rs.getString("title"), rs.getLong("revision"), rs.getString("active_turn_id"),
                rs.getLong("generation"), rs.getLong("created_at"), rs.getLong("updated_at"), rs.getLong("expires_at"));
    }

    private Row row(ResultSet rs, int index) throws SQLException {
        Content content;
        try {
            content = JSON.readValue(rs.getString("content_json"), Content.class);
        } catch (Exception invalid) {
            throw new BusinessException(503, "HISTORY_UNAVAILABLE", "历史消息暂不可用");
        }
        return new Row(rs.getString("message_id"), rs.getString("turn_id"), rs.getString("role"),
                rs.getLong("ordinal"), rs.getString("status"), content, rs.getLong("last_seq"),
                rs.getLong("created_at"), rs.getLong("updated_at"));
    }

    /** 使用本人创建键去重。重复请求不会重开已删除的空白标记。 */
    public Header create(long uid, Create input, long now, long expires) {
        db.update("""
                INSERT INTO agent_conversation
                  (conversation_id,user_id,create_request_id,city_code,title,created_at,updated_at,expires_at)
                VALUES (?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE revision=revision
                """, UUID.randomUUID().toString(), uid, input.createRequestId(), input.cityCode(),
                "新对话", now, now, expires);
        return db.query("""
                SELECT * FROM agent_conversation WHERE user_id=? AND create_request_id=?
                    AND deleted_at IS NULL AND expires_at>? FOR UPDATE
                """, this::header, uid, input.createRequestId(), now).stream().findFirst().orElseThrow(AgentHistoryRepository::missing);
    }

    private static BusinessException missing() {
        return BusinessException.notFound("CONVERSATION_NOT_FOUND", "对话不存在或已过期");
    }

    /** 不存在、非本人、已删及过期均返回相同结果。 */
    public Header owned(long uid, String id, boolean lock) {
        String query = "SELECT * FROM agent_conversation WHERE user_id=? AND conversation_id=?"
                + " AND deleted_at IS NULL AND expires_at>?" + (lock ? " FOR UPDATE" : "");
        return db.query(query, this::header, uid, id, System.currentTimeMillis())
                .stream().findFirst().orElseThrow(AgentHistoryRepository::missing);
    }

    /** 使用更新时刻与 UUID 作为联合游标，同毫秒更新的记录也可稳定翻页。 */
    public List<Header> list(long uid, long time, String id, int limit) {
        return db.query("""
                SELECT * FROM agent_conversation WHERE user_id=? AND deleted_at IS NULL AND expires_at>?
                  AND generation>0 AND (updated_at<? OR (updated_at=? AND conversation_id<?))
                ORDER BY updated_at DESC,conversation_id DESC LIMIT ?
                """, this::header, uid, System.currentTimeMillis(), time, time, id, limit);
    }

    /** 向前取最近消息，恢复上下文时仅取已经展示的回答。 */
    public List<Row> messages(Header h, long before, int limit, boolean repliesOnly) {
        return db.query("SELECT * FROM agent_conversation_message WHERE conversation_id=? AND ordinal<?"
                + (repliesOnly ? " AND `role`='ASSISTANT' AND last_seq>0" : "")
                + " ORDER BY ordinal DESC LIMIT ?", this::row, h.id(), before, limit);
    }

    /** 同一轮次只允许一组问题和回答。 */
    public List<Row> turn(Header h, String turnId) {
        return db.query("SELECT * FROM agent_conversation_message WHERE conversation_id=? AND turn_id=? ORDER BY ordinal",
                this::row, h.id(), turnId);
    }

    /** 标题变更推进版本，但不延长内容保留时间。 */
    public void rename(Header h, String title) {
        db.update("UPDATE agent_conversation SET title=?,revision=revision+1,updated_at=? WHERE conversation_id=?",
                title, System.currentTimeMillis(), h.id());
    }

    /** 在同一事务中替代旧轮、建立本轮消息对、推进代次和版本。 */
    public void start(Header h, String turnId, String question, String title, long now, long expires) {
        if (h.active() != null) {
            db.update("""
                    UPDATE agent_conversation_message SET status='STOPPED',updated_at=?
                    WHERE conversation_id=? AND turn_id=? AND status='GENERATING'
                    """, now, h.id(), h.active());
        }
        long generation = h.generation() + 1;
        db.update("""
                UPDATE agent_conversation SET active_turn_id=?,generation=?,revision=revision+1,title=?,
                    updated_at=?,expires_at=? WHERE conversation_id=?
                """, turnId, generation, title, now, expires, h.id());
        insert(h.id(), turnId, generation, now, "USER", "DONE", question, generation * 2 - 1);
        insert(h.id(), turnId, generation, now, "ASSISTANT", "GENERATING", "", generation * 2);
    }

    private void insert(String id, String turnId, long generation, long now,
                        String role, String status, String text, long ordinal) {
        db.update("""
                INSERT INTO agent_conversation_message
                  (message_id,conversation_id,turn_id,`role`,ordinal,generation,status,content_json,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, UUID.randomUUID().toString(), id, turnId, role, ordinal, generation, status,
                encode(new Content(text, List.of(), null)), now, now);
    }

    /** 仅允许当前代次推进到更大的序号，终态不可被重放覆盖。 */
    public void save(Header h, Progress progress, Content content) {
        long now = System.currentTimeMillis();
        int updated = db.update("""
                UPDATE agent_conversation_message SET content_json=?,status=?,last_seq=?,updated_at=?
                WHERE conversation_id=? AND generation=? AND turn_id=? AND `role`='ASSISTANT'
                  AND status='GENERATING' AND last_seq<?
                """, encode(content), progress.status(), progress.seq(), now,
                h.id(), progress.generation(), progress.turnId(), progress.seq());
        if (updated == 1 && !"GENERATING".equals(progress.status()))
            db.update("UPDATE agent_conversation SET active_turn_id=NULL WHERE conversation_id=? AND generation=?",
                    h.id(), h.generation());
    }

    /** 删除正文并清空可识别元数据，保留一天的去重标记。 */
    public void erase(Header h, long now) {
        db.update("DELETE FROM agent_conversation_message WHERE conversation_id=?", h.id());
        db.update("""
                UPDATE agent_conversation SET revision=revision+1,active_turn_id=NULL,deleted_at=?,expires_at=?,
                  city_code='',title='' WHERE conversation_id=?
                """, now, now + 86_400_000L, h.id());
    }

    /** 小批锁定过期行，供后台清理正文或最终移除删除标记。 */
    public List<Header> expired(long now) {
        return db.query("SELECT * FROM agent_conversation WHERE expires_at<=? ORDER BY expires_at LIMIT 50 FOR UPDATE",
                this::header, now);
    }

    /** 只清除已完成擦除且度过去重期的记录。 */
    public void purge(String id, long now) {
        db.update("DELETE FROM agent_conversation WHERE conversation_id=? AND deleted_at IS NOT NULL AND expires_at<=?",
                id, now);
    }
}
