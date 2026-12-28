package com.roamly.platform.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.*;
import java.util.*;

import static com.roamly.platform.service.AiPolicy.*;

/** 仅存供应商调用元数据，不保存提示词、用户标识、响应内容或密钥。 */
@Repository
public class AiUsageRepository {
    private final JdbcTemplate jdbc;

    public AiUsageRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    int save(Object data) {
        if (!(data instanceof List<?> events) || events.isEmpty() || events.size() > 16) return 0;
        List<Object[]> batch = new ArrayList<>();
        for (Object raw : events) {
            if (!(raw instanceof Map<?,?> e)) return 0;
            String id = UUID.fromString(String.valueOf(e.get("id"))).toString();
            String role = String.valueOf(e.get("role"));
            String status = String.valueOf(e.get("status"));
            if (!Set.of("FLASH","PLUS").contains(role) || !Set.of("OK","FAILED","CANCELLED").contains(status)) return 0;
            long actual = ((Number)e.get("tokens")).longValue();
            batch.add(new Object[]{ENV, id, MODEL, role, e.get("revision"), e.get("started"),
                    e.get("duration"), actual > 0 ? actual : null, status});
        }
        jdbc.batchUpdate("INSERT INTO ai_usage_event(env_code,call_id,model,model_role,revision_id,started_ms,"
                + "elapsed_ms,total_tokens,outcome) VALUES (?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE call_id=call_id", batch);
        return batch.size();
    }

    void summary(Map<String,Object> result) {
        var zone = ZoneId.of("Asia/Shanghai");
        long day = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli();
        var rows = jdbc.queryForList("""
                SELECT model, model_role AS role, env_code AS envCode, COUNT(*) AS requests,
                       SUM(total_tokens) AS tokens, COUNT(*)-COUNT(total_tokens) AS missing,
                       SUM(started_ms >= ?) AS todayRequests, SUM(IF(started_ms >= ?,total_tokens,NULL)) AS todayTokens,
                       SUM(outcome='FAILED') AS failures, SUM(outcome='CANCELLED') AS cancelled,
                       ROUND(AVG(elapsed_ms)) AS avgMs, MAX(started_ms) AS lastCall
                FROM ai_usage_event WHERE env_code=? GROUP BY env_code,model,model_role
                """, day, day, ENV);
        result.put("items", rows);
        for (String field : List.of("requests","tokens","missing","todayRequests","todayTokens","failures","cancelled")) {
            var values = rows.stream().map(r -> r.get(field)).filter(Objects::nonNull).toList();
            result.put(field, values.isEmpty() && field.endsWith("okens") ? null :
                    values.stream().mapToLong(n -> ((Number)n).longValue()).sum());
        }
        if (!result.get("missing").equals(0L)) result.put("complete", false);
    }
}
