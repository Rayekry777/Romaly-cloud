package com.roamly.support.service;

import com.roamly.clients.platform.SupportMediaClient;
import com.roamly.api.platform.SupportMediaObjectCommand;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 回收资格在附件表内原子登记。仅允许删除能确定归属的临时上传，绝不从文件名反查工单。 */
@Service
@EnableScheduling
public class AttachmentRecovery {
    private final JdbcTemplate jdbc;
    private final SupportMediaClient media;
    public AttachmentRecovery(JdbcTemplate jdbc, SupportMediaClient media) {
        this.jdbc=jdbc;
        this.media=media;
    }

    @Scheduled(initialDelay=120000,fixedDelay=60000)
    public void run() {
        jdbc.update("""
                UPDATE customer_service_attachment
                SET status='DELETED',deleted_at=CURRENT_TIMESTAMP,cleanup_after=CURRENT_TIMESTAMP
                WHERE status='TEMPORARY' AND message_id IS NULL AND bound_at IS NULL
                  AND expires_at<=CURRENT_TIMESTAMP AND deleted_at IS NULL
                ORDER BY expires_at,id LIMIT 25
                """);
        var due=jdbc.queryForList("""
                SELECT id,ticket_id,object_key,cleanup_attempts FROM customer_service_attachment
                WHERE status='DELETED' AND message_id IS NULL AND bound_at IS NULL
                  AND cleanup_after<=CURRENT_TIMESTAMP AND cleanup_attempts<5
                ORDER BY cleanup_after,id LIMIT 25
                """);
        for (var item:due) {
            long id=((Number)item.get("id")).longValue();
            String key=(String)item.get("object_key");
            int attempts=((Number)item.get("cleanup_attempts")).intValue();
            String prefix="customer-service/"+item.get("ticket_id")+"/";
            if(key==null || !key.matches(java.util.regex.Pattern.quote(prefix)+Long.toString(id)+"[.](jpg|png|webp)")) {
                jdbc.update("UPDATE customer_service_attachment SET cleanup_attempts=5 "
                        +"WHERE id=? AND status='DELETED' AND cleanup_attempts=?",id,attempts);
                continue;
            }
            int acquired=jdbc.update("""
                    UPDATE customer_service_attachment SET cleanup_attempts=cleanup_attempts+1,
                    cleanup_after=TIMESTAMPADD(MINUTE,?,CURRENT_TIMESTAMP)
                    WHERE id=? AND object_key=? AND status='DELETED' AND message_id IS NULL
                    AND bound_at IS NULL AND cleanup_after<=CURRENT_TIMESTAMP AND cleanup_attempts=?
                    """,1<<attempts,id,key,attempts);
            if(acquired!=1) continue;
            try {
                String trace=UUID.randomUUID().toString().replace("-","");
                var receipt=media.delete("support-delete-"+id, new SupportMediaObjectCommand(key),
                        trace, "00-"+trace+"-1234567890123456-01");
                if (receipt==null || !receipt.deleted() || !key.equals(receipt.objectKey())) continue;
                jdbc.update("""
                        UPDATE customer_service_attachment SET cleanup_after=NULL
                        WHERE id=? AND object_key=? AND status='DELETED' AND cleanup_attempts=?
                        """,id,key,attempts+1);
            } catch (RuntimeException failure) {
                org.slf4j.LoggerFactory.getLogger(AttachmentRecovery.class)
                    .warn("客服附件回收失败，编号={}，尝试次数={}",id,attempts+1);
            }
        }
    }

    public List<Map<String,Object>> inventory() {
        return jdbc.queryForList("""
                SELECT CONCAT('S-',id) AS ref,CAST(ticket_id AS CHAR) AS businessId,
                byte_size AS bytes,status,cleanup_attempts AS attempts,cleanup_after AS retryAt,
                CASE WHEN status<>'DELETED' THEN 'PROTECTED'
                     WHEN cleanup_after IS NULL THEN 'CLOSED'
                     WHEN cleanup_attempts>=5 THEN 'REVIEW' ELSE 'RETRY' END AS state
                FROM customer_service_attachment ORDER BY cleanup_after IS NULL,update_time DESC,id DESC LIMIT 50
                """);
    }
}
