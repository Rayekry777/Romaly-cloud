package com.roamly.platform.repository;

import com.roamly.platform.result.PageResult;
import com.roamly.platform.vo.AdminAuditLogVO;

import java.util.List;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只查询platform自有审计事实，不联表读取操作者账号信息。 */
@Repository
public class AdminAuditRepository {
    private final JdbcTemplate jdbc;
    public AdminAuditRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 先统计、再按创建时间和ID倒序分页；溢出页保持原页码与空集合。 */
    public PageResult<AdminAuditLogVO> page(int page, int size) {
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM operation_audit_log", Long.class);
        long offset = ((long) page - 1) * size;
        if (offset >= total) return new PageResult<>(List.of(), page, size, total);
        var rows = jdbc.query("SELECT id,actor_type,actor_id,action,object_type,object_id,result,reason,trace_id,create_time "
            + "FROM operation_audit_log ORDER BY create_time DESC,id DESC LIMIT ? OFFSET ?", (rs, index) ->
                new AdminAuditLogVO(rs.getString("id"), rs.getString("actor_type"), rs.getString("actor_id"),
                    rs.getString("action"), rs.getString("object_type"), rs.getString("object_id"),
                    rs.getString("result"), rs.getString("reason"), rs.getString("trace_id"),
                    rs.getObject("create_time", LocalDateTime.class)), size, offset);
        return new PageResult<>(rows, page, size, total);
    }

    /** 最多读取10001行审计事实，用额外一行判定同步导出超限。 */
    public List<List<String>> exportRows() {
        return jdbc.query("""
                SELECT id,actor_type,actor_id,action,object_type,object_id,result,create_time
                  FROM operation_audit_log ORDER BY id LIMIT 10001
                """, (result, index) -> List.of(
                    value(result.getObject("id")), value(result.getObject("actor_type")),
                    value(result.getObject("actor_id")), value(result.getObject("action")),
                    value(result.getObject("object_type")), value(result.getObject("object_id")),
                    value(result.getObject("result")), value(result.getObject("create_time"))));
    }

    private String value(Object value) {
        return value == null ? "" : value.toString();
    }
}
