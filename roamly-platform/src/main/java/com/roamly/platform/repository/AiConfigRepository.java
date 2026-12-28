package com.roamly.platform.repository;

import com.roamly.platform.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

/** 不可变版本与指针的唯一持久化入口。SQL 均限定当前部署的环境。 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class AiConfigRepository {
    private static final String ENV = "cloud";
    private final JdbcTemplate jdbc;
    private volatile long unavailableUntil;

    private static BusinessException unavailable() {
        return new BusinessException(503, "AI_SCHEMA_PENDING", "配置表尚未完成迁移，助手仅提供基础查询");
    }

    private void ensureReady() {
        if (System.currentTimeMillis() < unavailableUntil) throw unavailable();
    }

    private RuntimeException onSqlError(BadSqlGrammarException error) {
        String state = error.getSQLException().getSQLState();
        if (!"42S02".equals(state) && !"42S04".equals(state)) return error;
        unavailableUntil = System.currentTimeMillis() + 60000;
        log.warn("[AI 配置] 表尚未就绪，已暂停读取一分钟，环境={}", ENV);
        return unavailable();
    }

    public record Head(long active, Long draft, long version, long epoch) {}

    public record Revision(long id, String kind, long base, Long source, String json, String checksum,
                           long actor, String reason, String fingerprint, String targets, Instant createdAt) {}

    /** 空库只读返回受限基线。首次写入才创建并锁住指针行。 */
    public Head head(boolean lock) {
        ensureReady();
        try {
            return selectHead(lock);
        } catch (BadSqlGrammarException error) {
            throw onSqlError(error);
        }
    }

    private Head selectHead(boolean lock) {
        if (lock) jdbc.update("INSERT INTO ai_config_head(env_code) VALUES (?) ON DUPLICATE KEY UPDATE env_code=?", ENV, ENV);
        var rows = jdbc.query("SELECT active_revision_id,draft_revision_id,lock_version,policy_epoch "
                        + "FROM ai_config_head WHERE env_code=?" + (lock ? " FOR UPDATE" : ""),
                (r, i) -> new Head(r.getLong(1), r.getObject(2, Long.class), r.getLong(3), r.getLong(4)), ENV);
        return rows.isEmpty() ? new Head(0, null, 0, 0) : rows.get(0);
    }

    /** 按服务端摘要查重，绝不保存明文幂等键。 */
    public Revision request(String digest) {
        return query(" AND request_id=?", digest).stream().findFirst().orElse(null);
    }

    /** 读取指定版本，迁移前的受限基线由服务构造。 */
    public Revision revision(long id) {
        return query(" AND id=?", id).stream().findFirst().orElseThrow(
                () -> BusinessException.notFound("AI_REVISION_UNKNOWN", "未找到配置版本"));
    }

    /** 按版本号倒序分页，头指针 lock_version 等于已提交记录总数。 */
    public List<Revision> list(int page, int size) {
        return query(" ORDER BY id DESC LIMIT ? OFFSET ?", size, (long)(page - 1) * size);
    }

    private List<Revision> query(String clause, Object... args) {
        ensureReady();
        try {
            return selectVersions(clause, args);
        } catch (BadSqlGrammarException error) {
            throw onSqlError(error);
        }
    }

    private List<Revision> selectVersions(String clause, Object... args) {
        // 直接读取数据库的 Unix 时间，避免 JDBC 用与会话不一致的时区重解释 TIMESTAMP。
        // H2 的 UNIX_TIMESTAMP 只返回整秒，MySQL 则包含小数，统一单独取微秒部分。
        return jdbc.query("SELECT id,kind,base_revision_id,source_revision_id,config_json,checksum,operator_id,"
                        + "reason,request_hash,expected_instances,FLOOR(UNIX_TIMESTAMP(created_at)),"
                        + "EXTRACT(MICROSECOND FROM created_at) FROM ai_config_revision "
                        + "WHERE env_code='" + ENV + "' AND schema_version=1" + clause,
                (r, i) -> new Revision(r.getLong(1), r.getString(2), r.getLong(3), r.getObject(4, Long.class),
                        r.getString(5), r.getString(6), r.getLong(7), r.getString(8), r.getString(9),
                        r.getString(10), Instant.ofEpochSecond(r.getLong(11), r.getLong(12) * 1000L)), args);
    }

    /** 同一事务内追加版本、比较指针、递增代次并写入审计。 */
    public void append(Head previous, Revision next, String digest, boolean advancePolicy) {
        jdbc.update("INSERT INTO ai_config_revision(env_code,id,revision_no,kind,schema_version,base_revision_id,"
                        + "source_revision_id,config_json,checksum,operator_id,reason,request_id,request_hash,expected_instances) "
                        + "VALUES (?,?,?,?,1,?,?,?,?,?,?,?,?,?)", ENV, next.id, next.id, next.kind, next.base, next.source,
                next.json, next.checksum, next.actor, next.reason, digest, next.fingerprint, next.targets);
        boolean draft = "DRAFT".equals(next.kind);
        int changed = jdbc.update("UPDATE ai_config_head SET active_revision_id=?,draft_revision_id=?,lock_version=?,"
                        + "policy_epoch=?,updated_by=?,updated_at=CURRENT_TIMESTAMP(3) "
                        + "WHERE env_code=? AND active_revision_id=? AND lock_version=?",
                draft ? previous.active : next.id, draft ? next.id : null, next.id,
                advancePolicy ? previous.epoch + 1 : previous.epoch, next.actor, ENV, previous.active, previous.version);
        if (changed != 1) throw BusinessException.conflict("AI_CONFIG_STALE", "配置版本已变化");
        audit(next.actor, next.id, next.kind, true, next.checksum);
    }

    /** 只接收固定操作和服务端生成的安全摘要。 */
    public void audit(Long actor, long id, String action, boolean ok, String summary) {
        jdbc.update("INSERT INTO operation_audit_log(actor_type,actor_id,action,object_type,object_id,result,reason) "
                        + "VALUES (?,?,?,'AI_CONFIG',?,?,?)", actor == null ? "SYSTEM" : "ADMIN", actor, "AI_" + action,
                Long.toString(id), ok ? "SUCCEEDED" : "FAILED", ENV + " " + summary);
    }

    /** 仅保存去除问题、凭据和配置全文的展示报告。 */
    public void createReport(long actor,String id,long now,String gate,String payload) {
        jdbc.update("INSERT INTO ai_evaluation_report(env_code,job_id,actor_id,started_ms,expires_ms,gate_key,verdict,payload) VALUES(?,?,?,?,?,?,?,?)",
                ENV,id,actor,now,now+java.time.Duration.ofDays(30).toMillis(),gate,"QUEUED",payload);
    }

    /** 终态不可被迟到的执行器覆盖。 */
    public boolean saveReport(String id,String status,String payload) {
        return jdbc.update("UPDATE ai_evaluation_report SET verdict=?,payload=? WHERE env_code=? AND job_id=? AND verdict IN ('QUEUED','RUNNING')",
                status,payload,ENV,id)==1;
    }

    /** 所有查询限制环境、管理员及保留期。 */
    public List<String> reports(long actor,String id) {
        var sql="SELECT payload FROM ai_evaluation_report WHERE env_code=? AND actor_id=? AND expires_ms>? ";
        long now=System.currentTimeMillis();
        return id==null ? jdbc.queryForList(sql+"ORDER BY started_ms DESC,job_id DESC LIMIT 30",String.class,ENV,actor,now)
                : jdbc.queryForList(sql+"AND job_id=?",String.class,ENV,actor,now,id);
    }

    /** 发布只读取同一草稿、版本和规则的最后一次强制检查。 */
    public boolean passed(String gate) {
        return jdbc.queryForList("SELECT verdict FROM ai_evaluation_report WHERE env_code=? AND gate_key=? AND expires_ms>? AND started_ms>? ORDER BY started_ms DESC,job_id DESC LIMIT 1",
                String.class,ENV,gate,System.currentTimeMillis(),System.currentTimeMillis()-86400000L).equals(List.of("PASS"));
    }

    /** 限量清理本环境的到期报告。 */
    public void purgeReports() {
        jdbc.update("DELETE FROM ai_evaluation_report WHERE env_code=? AND expires_ms<=? LIMIT 500",ENV,System.currentTimeMillis());
    }
}
