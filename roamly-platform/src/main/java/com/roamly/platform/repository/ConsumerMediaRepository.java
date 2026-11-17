package com.roamly.platform.repository;

import com.roamly.platform.entity.ConsumerMediaAsset;
import com.roamly.platform.exception.BusinessException;

import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** media_asset与消费者内容媒体恢复状态的唯一持久化入口。 */
@Repository
public class ConsumerMediaRepository {
    private final JdbcTemplate jdbc;

    public ConsumerMediaRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 新建临时消费者媒体元数据。 */
    public ConsumerMediaAsset insertTemporary(ConsumerMediaAsset asset) {
        var key = new GeneratedKeyHolder();
        int affected = jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,width,height,status,expire_time)
                    VALUES (?,?,?,?,?,?,0,?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, asset.ownerUserId());
            statement.setString(2, asset.storagePath());
            statement.setString(3, asset.mimeType());
            statement.setLong(4, asset.fileSize());
            statement.setInt(5, asset.width());
            statement.setInt(6, asset.height());
            statement.setTimestamp(7, Timestamp.valueOf(asset.expireTime()));
            return statement;
        }, key);
        Number id = key.getKey();
        if (affected != 1 || id == null) throw new IllegalStateException("媒体资产记录创建失败");
        return new ConsumerMediaAsset(id.longValue(), asset.ownerUserId(), asset.storagePath(), asset.mimeType(),
                asset.fileSize(), asset.width(), asset.height(), 0, null, null, asset.expireTime());
    }

    /** 按ID读取或按升序加锁，固定并发锁顺序。 */
    public Map<Long, ConsumerMediaAsset> findAll(List<Long> ids, boolean lock) {
        if (ids.isEmpty()) return Map.of();
        List<Long> ordered = ids.stream().distinct().sorted().toList();
        String placeholders = String.join(",", Collections.nCopies(ordered.size(), "?"));
        String sql = """
                SELECT id,owner_user_id,storage_path,mime_type,file_size,width,height,status,bound_type,bound_id,expire_time
                FROM media_asset WHERE id IN (%s) ORDER BY id
                """.formatted(placeholders) + (lock ? " FOR UPDATE" : "");
        var result = new LinkedHashMap<Long, ConsumerMediaAsset>();
        jdbc.query(sql, (rs, row) -> map(rs), ordered.toArray()).forEach(asset -> result.put(asset.id(), asset));
        return Map.copyOf(result);
    }

    /** 查询点评当前已绑定媒体。 */
    public List<ConsumerMediaAsset> findBoundToReview(Long reviewId, boolean lock) {
        String sql = """
                SELECT id,owner_user_id,storage_path,mime_type,file_size,width,height,status,bound_type,bound_id,expire_time
                FROM media_asset WHERE status=1 AND bound_type=2 AND bound_id=? ORDER BY id
                """ + (lock ? " FOR UPDATE" : "");
        return jdbc.query(sql, (rs, row) -> map(rs), reviewId);
    }

    /** 查询动态当前已绑定媒体。 */
    public List<ConsumerMediaAsset> findBoundToPost(Long postId, boolean lock) {
        String sql = """
                SELECT id,owner_user_id,storage_path,mime_type,file_size,width,height,status,bound_type,bound_id,expire_time
                FROM media_asset WHERE status=1 AND bound_type=1 AND bound_id=? ORDER BY id
                """ + (lock ? " FOR UPDATE" : "");
        return jdbc.query(sql, (rs, row) -> map(rs), postId);
    }

    /** 读取单个媒体。 */
    public Optional<ConsumerMediaAsset> find(Long mediaId) {
        return jdbc.query("""
                SELECT id,owner_user_id,storage_path,mime_type,file_size,width,height,status,bound_type,bound_id,expire_time
                FROM media_asset WHERE id=?
                """, (rs, row) -> map(rs), mediaId).stream().findFirst();
    }

    /** 以返回给客户端的唯一相对路径查询消费者媒体。 */
    public Optional<ConsumerMediaAsset> findByStoragePath(String storagePath) {
        return jdbc.query("""
                SELECT id,owner_user_id,storage_path,mime_type,file_size,width,height,status,bound_type,bound_id,expire_time
                FROM media_asset WHERE storage_path=?
                """, (rs, row) -> map(rs), storagePath).stream().findFirst();
    }

    /** 把仍有效的临时媒体锁定到点评。 */
    public void bindTemporary(Long mediaId, Long ownerUserId, Long reviewId, LocalDateTime now) {
        int affected = jdbc.update("""
                UPDATE media_asset SET status=1,bound_type=2,bound_id=?,expire_time=NULL
                WHERE id=? AND owner_user_id=? AND status=0 AND bound_type IS NULL AND bound_id IS NULL AND expire_time>?
                """, reviewId, mediaId, ownerUserId, Timestamp.valueOf(now));
        if (affected != 1) throw BusinessException.conflict("MEDIA_ALREADY_BOUND", "媒体资产状态已变化，请重新上传");
    }

    /** 把仍有效的POST临时媒体锁定到动态。 */
    public void bindTemporaryToPost(Long mediaId, Long ownerUserId, Long postId, LocalDateTime now) {
        int affected = jdbc.update("""
                UPDATE media_asset SET status=1,bound_type=1,bound_id=?,expire_time=NULL
                WHERE id=? AND owner_user_id=? AND status=0 AND bound_type IS NULL AND bound_id IS NULL AND expire_time>?
                """, postId, mediaId, ownerUserId, Timestamp.valueOf(now));
        if (affected != 1) throw BusinessException.conflict("MEDIA_ALREADY_BOUND", "媒体资产状态已变化，请重新上传");
    }

    /** 回滚准备时，只释放仍属于该点评的本次新增媒体。 */
    public void restoreTemporary(Long mediaId, Long ownerUserId, Long reviewId, LocalDateTime expiresAt) {
        int affected = jdbc.update("""
                UPDATE media_asset SET status=0,bound_type=NULL,bound_id=NULL,expire_time=?
                WHERE id=? AND owner_user_id=? AND status=1 AND bound_type=2 AND bound_id=?
                """, Timestamp.valueOf(expiresAt), mediaId, ownerUserId, reviewId);
        if (affected != 1) throw BusinessException.conflict("MEDIA_BINDING_CHANGED", "点评媒体状态已变化");
    }

    /** 回滚动态媒体准备时释放本次新增媒体。 */
    public void restoreTemporaryFromPost(Long mediaId, Long ownerUserId, Long postId, LocalDateTime expiresAt) {
        int affected = jdbc.update("""
                UPDATE media_asset SET status=0,bound_type=NULL,bound_id=NULL,expire_time=?
                WHERE id=? AND owner_user_id=? AND status=1 AND bound_type=1 AND bound_id=?
                """, Timestamp.valueOf(expiresAt), mediaId, ownerUserId, postId);
        if (affected != 1) throw BusinessException.conflict("MEDIA_BINDING_CHANGED", "动态媒体状态已变化");
    }

    /** 提交替换时保留绑定审计字段并进入对象清理重试状态。 */
    public void markDeleted(Long mediaId, Long reviewId, LocalDateTime now) {
        int affected = jdbc.update("""
                UPDATE media_asset SET status=2,expire_time=?
                WHERE id=? AND status=1 AND bound_type=2 AND bound_id=?
                """, Timestamp.valueOf(now), mediaId, reviewId);
        if (affected != 1) throw BusinessException.conflict("MEDIA_BINDING_CHANGED", "点评媒体状态已变化");
    }

    /** 提交动态媒体替换时进入对象清理重试状态。 */
    public void markPostMediaDeleted(Long mediaId, Long postId, LocalDateTime now) {
        int affected = jdbc.update("""
                UPDATE media_asset SET status=2,expire_time=?
                WHERE id=? AND status=1 AND bound_type=1 AND bound_id=?
                """, Timestamp.valueOf(now), mediaId, postId);
        if (affected != 1) throw BusinessException.conflict("MEDIA_BINDING_CHANGED", "动态媒体状态已变化");
    }

    /** 删除临时媒体；已删除幂等，已绑定保持冲突语义。 */
    public DeleteDecision deleteTemporary(Long ownerUserId, Long mediaId, LocalDateTime now) {
        List<ConsumerMediaAsset> rows = jdbc.query("""
                SELECT id,owner_user_id,storage_path,mime_type,file_size,width,height,status,bound_type,bound_id,expire_time
                FROM media_asset WHERE id=? FOR UPDATE
                """, (rs, row) -> map(rs), mediaId);
        if (rows.isEmpty()) throw BusinessException.notFound("MEDIA_NOT_FOUND", "媒体资产不存在");
        ConsumerMediaAsset asset = rows.getFirst();
        if (!ownerUserId.equals(asset.ownerUserId())) {
            throw BusinessException.forbidden("MEDIA_NOT_OWNED", "无权操作该媒体资产");
        }
        if (asset.status() == 2) return new DeleteDecision(asset, false);
        if (asset.status() == 1) throw BusinessException.conflict("MEDIA_ALREADY_BOUND", "媒体资产已绑定业务，不能删除");
        int affected = jdbc.update("UPDATE media_asset SET status=2,expire_time=? WHERE id=? AND status=0",
                Timestamp.valueOf(now), mediaId);
        if (affected != 1) throw BusinessException.conflict("MEDIA_ALREADY_BOUND", "媒体资产状态已变化");
        return new DeleteDecision(asset, true);
    }

    /** 对象删除成功后清除清理重试时间。 */
    public void confirmObjectDeleted(Long mediaId) {
        jdbc.update("UPDATE media_asset SET expire_time=NULL WHERE id=? AND status=2", mediaId);
    }

    /** 按到期时间有限读取临时消费者媒体。 */
    public List<ConsumerMediaAsset> findExpiredTemporary(LocalDateTime now, int limit) {
        return jdbc.query("""
                SELECT id,owner_user_id,storage_path,mime_type,file_size,width,height,status,bound_type,bound_id,expire_time
                FROM media_asset WHERE status=0 AND expire_time<=?
                ORDER BY expire_time,id LIMIT ?
                """, (rs, row) -> map(rs), Timestamp.valueOf(now), limit);
    }

    /** 仅把仍过期且未绑定的消费者媒体推进到对象清理重试状态。 */
    public boolean markExpiredTemporary(Long mediaId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE media_asset SET status=2,expire_time=?
                WHERE id=? AND status=0 AND bound_type IS NULL AND bound_id IS NULL AND expire_time<=?
                """, Timestamp.valueOf(now), mediaId, Timestamp.valueOf(now)) == 1;
    }

    /** 有限读取尚未确认对象删除成功的消费者媒体。 */
    public List<ConsumerMediaAsset> findPendingObjectCleanup(int limit) {
        return jdbc.query("""
                SELECT id,owner_user_id,storage_path,mime_type,file_size,width,height,status,bound_type,bound_id,expire_time
                FROM media_asset WHERE status=2 AND expire_time IS NOT NULL
                ORDER BY expire_time,id LIMIT ?
                """, (rs, row) -> map(rs), limit);
    }

    /** 锁定点评的恢复状态。 */
    public Optional<BindingState> lockBinding(Long reviewId) {
        return jdbc.query("""
                SELECT review_id,operation_id,owner_user_id,previous_media_ids,target_media_ids,state
                FROM media_review_binding_state WHERE review_id=? FOR UPDATE
                """, (rs, row) -> new BindingState(rs.getLong(1), rs.getString(2), rs.getLong(3),
                        rs.getString(4), rs.getString(5), rs.getString(6)), reviewId).stream().findFirst();
    }

    /** 在读取状态前原子创建占位行，使首次并发准备也能按点评串行化。 */
    public void claimBinding(Long reviewId, String operationId, Long ownerUserId) {
        jdbc.update("""
                INSERT IGNORE INTO media_review_binding_state(
                  review_id,operation_id,owner_user_id,previous_media_ids,target_media_ids,state)
                VALUES (?,?,?,'[]','[]','PREPARED')
                """, reviewId, operationId, ownerUserId);
    }

    /** 无锁读取已提交的恢复状态，用于事务外对象清理。 */
    public Optional<BindingState> findBinding(Long reviewId) {
        return jdbc.query("""
                SELECT review_id,operation_id,owner_user_id,previous_media_ids,target_media_ids,state
                FROM media_review_binding_state WHERE review_id=?
                """, (rs, row) -> new BindingState(rs.getLong(1), rs.getString(2), rs.getLong(3),
                        rs.getString(4), rs.getString(5), rs.getString(6)), reviewId).stream().findFirst();
    }

    /** 保存新的准备状态；调用方已持有review行锁或正在创建唯一行。 */
    public void savePrepared(Long reviewId, String operationId, Long ownerUserId,
            String previousJson, String targetJson) {
        jdbc.update("""
                INSERT INTO media_review_binding_state(review_id,operation_id,owner_user_id,previous_media_ids,target_media_ids,state)
                VALUES (?,?,?,?,?,'PREPARED')
                ON DUPLICATE KEY UPDATE operation_id=VALUES(operation_id),owner_user_id=VALUES(owner_user_id),
                  previous_media_ids=VALUES(previous_media_ids),target_media_ids=VALUES(target_media_ids),state='PREPARED'
                """, reviewId, operationId, ownerUserId, previousJson, targetJson);
    }

    /** 只允许预期操作推进状态。 */
    public void updateBindingState(Long reviewId, String operationId, String from, String to) {
        int affected = jdbc.update("""
                UPDATE media_review_binding_state SET state=?
                WHERE review_id=? AND operation_id=? AND state=?
                """, to, reviewId, operationId, from);
        if (affected != 1) throw BusinessException.conflict("MEDIA_BINDING_CHANGED", "点评媒体操作状态已变化");
    }

    /** 锁定动态媒体恢复状态。 */
    public Optional<BindingState> lockPostBinding(Long postId) {
        return jdbc.query("""
                SELECT post_id,operation_id,owner_user_id,previous_media_ids,target_media_ids,state
                FROM media_post_binding_state WHERE post_id=? FOR UPDATE
                """, (rs, row) -> new BindingState(rs.getLong(1), rs.getString(2), rs.getLong(3),
                        rs.getString(4), rs.getString(5), rs.getString(6)), postId).stream().findFirst();
    }

    /** 首次动态媒体准备时原子创建串行化占位。 */
    public void claimPostBinding(Long postId, String operationId, Long ownerUserId) {
        jdbc.update("""
                INSERT IGNORE INTO media_post_binding_state(
                  post_id,operation_id,owner_user_id,previous_media_ids,target_media_ids,state)
                VALUES (?,?,?,'[]','[]','PREPARED')
                """, postId, operationId, ownerUserId);
    }

    /** 保存动态媒体准备状态。 */
    public void savePostPrepared(Long postId, String operationId, Long ownerUserId,
            String previousJson, String targetJson) {
        jdbc.update("""
                INSERT INTO media_post_binding_state(post_id,operation_id,owner_user_id,previous_media_ids,target_media_ids,state)
                VALUES (?,?,?,?,?,'PREPARED')
                ON DUPLICATE KEY UPDATE operation_id=VALUES(operation_id),owner_user_id=VALUES(owner_user_id),
                  previous_media_ids=VALUES(previous_media_ids),target_media_ids=VALUES(target_media_ids),state='PREPARED'
                """, postId, operationId, ownerUserId, previousJson, targetJson);
    }

    /** 无锁读取动态媒体恢复状态。 */
    public Optional<BindingState> findPostBinding(Long postId) {
        return jdbc.query("""
                SELECT post_id,operation_id,owner_user_id,previous_media_ids,target_media_ids,state
                FROM media_post_binding_state WHERE post_id=?
                """, (rs, row) -> new BindingState(rs.getLong(1), rs.getString(2), rs.getLong(3),
                        rs.getString(4), rs.getString(5), rs.getString(6)), postId).stream().findFirst();
    }

    /** 只允许预期动态媒体操作推进状态。 */
    public void updatePostBindingState(Long postId, String operationId, String from, String to) {
        int affected = jdbc.update("""
                UPDATE media_post_binding_state SET state=?
                WHERE post_id=? AND operation_id=? AND state=?
                """, to, postId, operationId, from);
        if (affected != 1) throw BusinessException.conflict("MEDIA_BINDING_CHANGED", "动态媒体操作状态已变化");
    }

    private ConsumerMediaAsset map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Number boundType = (Number) rs.getObject("bound_type");
        Number boundId = (Number) rs.getObject("bound_id");
        Timestamp expiry = rs.getTimestamp("expire_time");
        return new ConsumerMediaAsset(rs.getLong("id"), rs.getLong("owner_user_id"),
                rs.getString("storage_path"), rs.getString("mime_type"), rs.getLong("file_size"),
                rs.getInt("width"), rs.getInt("height"), rs.getInt("status"),
                boundType == null ? null : boundType.intValue(), boundId == null ? null : boundId.longValue(),
                expiry == null ? null : expiry.toLocalDateTime());
    }

    public record DeleteDecision(ConsumerMediaAsset asset, boolean deleteObject) {}
    public record BindingState(Long reviewId, String operationId, Long ownerUserId,
            String previousMediaIds, String targetMediaIds, String state) {}
}
