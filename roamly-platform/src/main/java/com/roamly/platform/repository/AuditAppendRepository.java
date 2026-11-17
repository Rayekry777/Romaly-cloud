package com.roamly.platform.repository;

import com.roamly.api.platform.AuditAppendCommand;
import java.sql.Statement;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 仅追加platform自有审计事实，记录ID与创建时间由数据库生成。 */
@Repository
public class AuditAppendRepository {
    private final JdbcTemplate jdbc;
    public AuditAppendRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    /** 调用者保证与命令回执处于同一本地事务，失败不得保留半条幂等结果。 */
    public String append(AuditAppendCommand c) {
        var key=new GeneratedKeyHolder();
        jdbc.update(connection->{
            var statement=connection.prepareStatement("INSERT INTO operation_audit_log(actor_type,actor_id,action,object_type,object_id,result,reason,trace_id) VALUES (?,?,?,?,?,?,?,?)",Statement.RETURN_GENERATED_KEYS);
            statement.setString(1,c.actorType());statement.setObject(2,c.actorId()==null?null:Long.valueOf(c.actorId()));
            statement.setString(3,c.action());statement.setString(4,c.objectType());statement.setString(5,c.objectId());
            statement.setString(6,c.result());statement.setString(7,c.reason());statement.setString(8,c.traceId());
            return statement;
        },key);
        return java.util.Objects.requireNonNull(key.getKey()).toString();
    }
}
