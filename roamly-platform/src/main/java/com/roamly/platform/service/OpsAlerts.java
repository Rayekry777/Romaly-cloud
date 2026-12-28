package com.roamly.platform.service;

import com.roamly.platform.exception.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;
import static com.roamly.platform.service.AiPolicy.ENV;

/** 告警实例独立于个人已读状态。采集失败不推断已恢复。 */
@Service
public class OpsAlerts {
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;

    public OpsAlerts(JdbcTemplate jdbc, StringRedisTemplate redis) {
        this.jdbc=jdbc;
        this.redis=redis;
    }

    @Scheduled(initialDelay=30000,fixedDelay=30000)
    public void sample() {
        long now=System.currentTimeMillis();
        Map<String,String[]> local=new HashMap<>();
        try { redis.hasKey("ops:"+ENV+":ping"); }
        catch (RuntimeException unavailable) { local.put("redis",new String[]{"Redis 不可用","CRITICAL"}); }
        if (Runtime.getRuntime().freeMemory()+Runtime.getRuntime().maxMemory()
                -Runtime.getRuntime().totalMemory()<Runtime.getRuntime().maxMemory()/10)
            local.put("heap",new String[]{"JVM 堆占用超过 90%","WARNING"});
        if (new java.io.File(".").getUsableSpace()<1024L*1024*1024)
            local.put("disk",new String[]{"工作盘可用空间低于 1 GiB","CRITICAL"});
        if (monitorCloud) {
            try {
                sync("Alertmanager",upstream(),now);
            } catch (Exception unavailable) {
                if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
                local.put("collector",new String[]{"Alertmanager 无法采集，保留上次告警","WARNING"});
            }
        }
        sync("JVM",local,now);
    }

    @org.springframework.beans.factory.annotation.Value("${ROAMLY_MONITOR_CLOUD:false}")
    private boolean monitorCloud;
    private final java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1)).build();

    // 固定内网服务与路径。只保留规则名、级别和指纹，不保存原始注解与标签。
    private Map<String,String[]> upstream() throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                "http://alertmanager:9093/api/v2/alerts?active=true&silenced=false&inhibited=false&unprocessed=false"))
                .timeout(Duration.ofSeconds(2)).GET().build();
        var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode()!=200 || response.body().length>2_000_000) throw new IllegalStateException();
        var items=tools.jackson.databind.json.JsonMapper.builder().build().readTree(response.body());
        if (!items.isArray()) throw new IllegalStateException();
        Map<String,String[]> alerts=new HashMap<>();
        for (var item:items) {
            String finger=item.path("fingerprint").asString("");
            String name=item.at("/labels/alertname").asString("");
            if (!finger.matches("[0-9a-f]{8,64}") || !name.matches("[A-Za-z0-9_:. -]{1,100}"))
                throw new IllegalStateException();
            String level=item.at("/labels/severity").asString("");
            alerts.put(finger,new String[]{name, "critical".equalsIgnoreCase(level)?"CRITICAL":"WARNING"});
        }
        return alerts;
    }

    void sync(String source, Map<String,String[]> events, long now) {
        events.forEach((key,fields)->jdbc.update("""
                INSERT INTO ops_alert(env_code,source_name,fingerprint,active_key,title,severity,first_ms,last_ms)
                VALUES (?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE last_ms=GREATEST(last_ms,?),severity=?
                """,ENV,source,key,key,fields[0],fields[1],now,now,now,fields[1]));
        var open=jdbc.queryForList("SELECT active_key FROM ops_alert WHERE env_code=? AND source_name=? "
                +"AND active_key IS NOT NULL AND last_ms<?",String.class,ENV,source,now);
        for (String key:open) if(!events.containsKey(key))
            jdbc.update("UPDATE ops_alert SET active_key=NULL,recovered_ms=? WHERE env_code=? AND source_name=? "
                    +"AND active_key=? AND last_ms<?",now,ENV,source,key,now);
    }

    public List<Map<String,Object>> list(long actor) {
        return jdbc.query("""
                SELECT a.*,r.read_ms FROM ops_alert a LEFT JOIN ops_alert_read r ON r.alert_id=a.id AND r.admin_id=?
                WHERE env_code=? ORDER BY recovered_ms IS NULL DESC,last_ms DESC,id DESC LIMIT 100
                """,(rs,n)->{
            Map<String,Object> row=new LinkedHashMap<>();
            row.put("id",rs.getString("id"));
            row.put("title",rs.getString("title"));
            row.put("envCode",ENV);
            row.put("severity",rs.getString("severity"));
            row.put("detail",rs.getString("source_name")+" · "+rs.getString("fingerprint"));
            row.put("createdAt",Instant.ofEpochMilli(rs.getLong("first_ms")).toString());
            row.put("read",rs.getObject("read_ms")!=null);
            row.put("ackBy",rs.getString("ack_by"));
            row.put("status",rs.getObject("recovered_ms")!=null?"RESOLVED":"FIRING");
            return row;
        },actor,ENV);
    }

    public boolean read(long id,long actor) {
        jdbc.update("INSERT INTO ops_alert_read(alert_id,admin_id,read_ms) SELECT id,?,? FROM ops_alert "
                +"WHERE env_code=? AND id=? ON DUPLICATE KEY UPDATE read_ms=read_ms",actor,System.currentTimeMillis(),ENV,id);
        return true;
    }

    @Transactional
    public boolean ack(long id,long actor,String reason) {
        if(reason==null || reason.isBlank() || reason.length()>150)
            throw BusinessException.conflict("INVALID_REASON","请填写 1 至 150 字的确认原因");
        int updated=jdbc.update("UPDATE ops_alert SET ack_by=?,ack_ms=? WHERE env_code=? AND id=? "
                +"AND ack_by IS NULL AND recovered_ms IS NULL",actor,System.currentTimeMillis(),ENV,id);
        if(updated!=1) throw BusinessException.conflict("ALERT_CHANGED","告警不存在、已确认或已恢复");
        jdbc.update("INSERT INTO operation_audit_log(actor_type,actor_id,action,object_type,object_id,result,reason) "
                +"VALUES ('ADMIN',?,'ALERT_ACK','OPS_ALERT',?,'SUCCEEDED',?)",actor,Long.toString(id),reason.strip());
        return read(id,actor);
    }
}
