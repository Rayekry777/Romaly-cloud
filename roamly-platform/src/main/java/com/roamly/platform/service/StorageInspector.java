package com.roamly.platform.service;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.storage.ObjectStoragePort;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 只从持有方的受管记录取得对象键。未证明引用已解除时只复查，不删除文件。 */
@Service
@RequiredArgsConstructor
public class StorageInspector {
    private final JdbcTemplate jdbc;
    private final ObjectStoragePort storage;
    private static final String ASSETS = """
            SELECT CONCAT('B-',id) ref,purpose category,status,byte_size bytes,mime_type mime,
                   object_key object_name,owner_id owner_ref,expires_at expiry,update_time modified
            FROM business_media_asset
            UNION ALL
            SELECT CONCAT('M-',id),CASE bound_type WHEN 1 THEN 'POST' WHEN 2 THEN 'REVIEW'
                   WHEN 3 THEN 'AVATAR' ELSE 'MEDIA' END,
                   CASE status WHEN 0 THEN 'TEMPORARY' WHEN 1 THEN 'BOUND' ELSE 'DELETED' END,
                   file_size,mime_type,storage_path,bound_id,expire_time,update_time FROM media_asset
            """;
    private static final String FROM = " FROM (" + ASSETS + ") f LEFT JOIN storage_check c ON c.asset_ref=f.ref ";
    private static final String PROJECTION = """
            SELECT f.ref,f.category,f.status,f.bytes,f.mime,CAST(f.owner_ref AS CHAR) AS businessId,
                   f.expiry, c.checked_at AS checkedAt,
                   CASE WHEN f.modified>c.checked_at OR c.verdict IS NULL THEN 'UNCHECKED'
                   ELSE c.verdict END AS verdict
            """;

    public Map<String,Object> summary() {
        return jdbc.queryForMap("""
                SELECT COUNT(*) AS total,COALESCE(SUM(bytes),0) AS volume,
                COUNT(IF(verdict='OK',1,NULL)) AS verified,MAX(checkedAt) AS lastCheck,
                COUNT(IF(verdict='UNCHECKED',1,NULL)) AS pending,
                COUNT(IF(verdict NOT IN ('OK','UNCHECKED'),1,NULL)) AS findings
                FROM (
                """ + PROJECTION + FROM + " WHERE f.status<>'DELETED') inventory");
    }

    public List<Map<String,Object>> files(String cursor,boolean issues) {
        return jdbc.queryForList("SELECT * FROM (" + PROJECTION + FROM + ") inventory WHERE ref>? "
                + (issues ? "AND verdict NOT IN ('UNCHECKED','OK') " : "")
                + "ORDER BY ref LIMIT 50",cursor);
    }

    public List<Map<String,Object>> jobs() {
        return jdbc.queryForList("SELECT id,asset_ref AS ref,state,created_at AS createdAt,finished_at AS finishedAt "
                + "FROM storage_job WHERE state<>'PREVIEW' ORDER BY created_at DESC LIMIT 50");
    }

    /** 只做反向清点。无本域记录的文件可能由其他服务持有，不能据此删除。 */
    public Map<String,Object> inventory() {
        List<String> keys;
        try { keys=storage.inventory(10001); }
        catch(RuntimeException ex) {
            throw new BusinessException(503,"STORAGE_INVENTORY_UNAVAILABLE","存储清点失败，请核对连接和列举权限");
        }
        var known=new HashSet<>(jdbc.queryForList("SELECT object_name FROM ("+ASSETS+") f WHERE status<>'DELETED'",String.class));
        var unknown=new ArrayList<String>();
        int protectedCount=0;
        for(String key:keys.stream().limit(10000).toList()) {
            if(known.contains(key)||known.contains("/media/"+key)) continue;
            if(key.startsWith("customer-service/")||key.startsWith("seed/")) {
                protectedCount++;
                continue;
            }
            unknown.add(fingerprint(Map.of("key",key)).substring(0,16));
        }
        return Map.of("scanned",Math.min(keys.size(),10000),"truncated",keys.size()>10000,
            "protectedCount",protectedCount,"unmatched",unknown.size(),"samples",unknown.stream().limit(20).toList());
    }

    /** 只允许操作本次新生成的专用探针，读取内容不符时禁止清理。 */
    String probe(String id) {
        String key="roamly-probes/"+UUID.fromString(id)+".bin";
        byte[] payload=("roamly-probe:"+id).getBytes(StandardCharsets.UTF_8);
        try {
            storage.put(key,"application/octet-stream",payload);
            if(!Arrays.equals(payload,storage.get(key).content())) return "MISMATCH";
        } catch(RuntimeException failure) {
            return "UNVERIFIED";
        }
        try {
            storage.delete(key);
            return "OK";
        } catch(RuntimeException failure) {
            return "PROBE_RETRY";
        }
    }

    private Map<String,Object> asset(String ref) {
        var rows=jdbc.queryForList("SELECT * FROM ("+ASSETS+") f WHERE ref=? AND status<>'DELETED'",ref);
        if (rows.size()!=1) throw changed();
        return rows.getFirst();
    }

    private static String fingerprint(Map<String,Object> row) {
        try {
            byte[] bytes=new TreeMap<>(row).toString().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private String verify(Map<String,Object> row) {
        String key=(String)row.get("object_name");
        if (key==null || key.contains("..") || key.contains("\\")) return "INVALID";
        if (row.get("ref").toString().startsWith("M-")) {
            if (!key.startsWith("/media/")) return "INVALID";
            key=key.substring(7);
        }
        try {
            var actual=storage.get(key);
            return actual.content().length==((Number)row.get("bytes")).longValue()
                    && Objects.equals(actual.contentType(),row.get("mime")) ? "OK" : "MISMATCH";
        } catch (RuntimeException unavailable) {
            return "UNVERIFIED";
        }
    }

    private String check(String ref,String version) {
        var row=asset(ref);
        String hash=fingerprint(row);
        if (version!=null && !hash.equals(version)) throw changed();
        String verdict=verify(row);
        if (!hash.equals(fingerprint(asset(ref)))) throw changed();
        jdbc.update("""
                INSERT INTO storage_check(asset_ref,version_hash,verdict,checked_at)
                VALUES(?,?,?,CURRENT_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE
                version_hash=?,verdict=?,checked_at=CURRENT_TIMESTAMP(3)
                """,ref,hash,verdict,hash,verdict);
        return verdict;
    }

    @Scheduled(initialDelayString="${storage.scan.initial-ms:180000}",fixedDelayString="${storage.scan.interval-ms:300000}")
    public synchronized void inspect() { scan(); }

    public synchronized int scan() {
        var refs=jdbc.queryForList("SELECT f.ref"+FROM+" WHERE f.status<>'DELETED' "
                +"ORDER BY c.checked_at,f.ref LIMIT 10",String.class);
        int count=0;
        for (String ref:refs) {
            try { check(ref,null); count++; }
            catch (BusinessException stale) { /* 并发变更，下一批重查 */ }
        }
        return count;
    }

    @Transactional
    public String preview(long actor,String ref,String reason) {
        if (reason==null || reason.isBlank() || reason.length()>150)
            throw BusinessException.conflict("INVALID_REASON","请填写 1 至 150 字的复查原因");
        String id=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO storage_job(id,actor_id,asset_ref,version_hash,reason,state,created_at) "
                +"VALUES(?,?,?,?,?,'PREVIEW',CURRENT_TIMESTAMP(3))",id,actor,ref,"ISOLATED_PROBE".equals(ref)?fingerprint(Map.of("bucket",storage.bucketName())):fingerprint(asset(ref)),reason);
        return id;
    }

    @Transactional
    public String confirm(long actor,String id) {
        var list=jdbc.queryForList("SELECT *,created_at>CURRENT_TIMESTAMP(3)-INTERVAL 5 MINUTE AS valid_now "
                +"FROM storage_job WHERE id=? AND actor_id=? FOR UPDATE",id,actor);
        if(list.size()!=1) throw changed();
        var job=list.getFirst();
        if (!"PREVIEW".equals(job.get("state"))) return job.get("state").toString();
        if (!"1".equals(String.valueOf(job.get("valid_now")))) throw changed();
        boolean probing="ISOLATED_PROBE".equals(job.get("asset_ref"));
        if(probing && !fingerprint(Map.of("bucket",storage.bucketName())).equals(job.get("version_hash"))) throw changed();
        if(probing) jdbc.update("INSERT INTO operation_audit_log(actor_type,actor_id,action,object_type,object_id,result,reason) "
                +"VALUES ('ADMIN',?,'STORAGE_PROBE_APPROVED','STORAGE_JOB',?,'SUCCEEDED',?)",actor,id,job.get("reason"));
        String result=probing ? probe(id) : check(job.get("asset_ref").toString(),job.get("version_hash").toString());
        jdbc.update("UPDATE storage_job SET state=?,finished_at=CURRENT_TIMESTAMP(3) WHERE id=?",result,id);
        jdbc.update("INSERT INTO operation_audit_log(actor_type,actor_id,action,object_type,object_id,result,reason) "
                +"VALUES ('ADMIN',?,?,'STORAGE_JOB',?,?,?)",actor,probing?"STORAGE_PROBE":"STORAGE_RECHECK",
                id,"OK".equals(result)?"SUCCEEDED":"FAILED",job.get("reason"));
        return result;
    }

    private static BusinessException changed() {
        return BusinessException.conflict("STORAGE_CHANGED","记录已变化或确认已失效，请刷新后重新预览");
    }
}
