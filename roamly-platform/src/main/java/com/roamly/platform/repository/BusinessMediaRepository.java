package com.roamly.platform.repository;

import com.roamly.platform.entity.BusinessMediaAsset;
import com.roamly.platform.enums.BusinessMediaPurpose;
import com.roamly.platform.enums.BusinessMediaStatus;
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
import org.springframework.transaction.support.TransactionTemplate;

/** 只访问platform自有business_media_asset，并提供删除时的行锁状态转换。 */
@Repository
public class BusinessMediaRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public BusinessMediaRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /** 插入临时媒体元数据并返回数据库生成ID。 */
    public BusinessMediaAsset insertTemporary(BusinessMediaAsset asset) {
        var key = new GeneratedKeyHolder();
        int affected = jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO business_media_asset(
                      uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,
                      mime_type,byte_size,width,height,expires_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, asset.uploaderMerchantAccountId());
            statement.setString(2, asset.purpose().name());
            statement.setString(3, asset.status().name());
            statement.setString(4, asset.bucketName());
            statement.setString(5, asset.objectKey());
            statement.setString(6, asset.originalFilename());
            statement.setString(7, asset.mimeType());
            statement.setLong(8, asset.byteSize());
            statement.setInt(9, asset.width());
            statement.setInt(10, asset.height());
            statement.setTimestamp(11, Timestamp.valueOf(asset.expiresAt()));
            return statement;
        }, key);
        Number id = key.getKey();
        if (affected != 1 || id == null) throw new IllegalStateException("经营媒体记录创建失败");
        return new BusinessMediaAsset(id.longValue(), asset.uploaderMerchantAccountId(), asset.purpose(),
                asset.status(), asset.bucketName(), asset.objectKey(), asset.originalFilename(), asset.mimeType(),
                asset.byteSize(), asset.width(), asset.height(), null, null, null, asset.expiresAt());
    }

    /** 补偿删除尚未绑定的复制媒体元数据。 */
    public void deleteUnboundTemporary(Long mediaId) {
        jdbc.update("DELETE FROM business_media_asset WHERE id=? AND status='TEMPORARY' AND owner_type IS NULL", mediaId);
    }

    /** 按主键读取platform权威媒体元数据。 */
    public Optional<BusinessMediaAsset> find(Long mediaId) {
        return jdbc.query("""
                SELECT id,uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,
                       mime_type,byte_size,width,height,owner_type,owner_id,sort_order,expires_at
                FROM business_media_asset WHERE id=?
                """, (rs, row) -> map(rs), mediaId).stream().findFirst();
    }

    /** 按ID升序读取或加锁，固定锁顺序避免同一申请的并发命令互锁。 */
    public Map<Long, BusinessMediaAsset> findAll(List<Long> ids, boolean lock) {
        if (ids.isEmpty()) return Map.of();
        List<Long> ordered = ids.stream().distinct().sorted().toList();
        String placeholders = String.join(",", Collections.nCopies(ordered.size(), "?"));
        String sql = """
                SELECT id,uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,
                       mime_type,byte_size,width,height,owner_type,owner_id,sort_order,expires_at
                FROM business_media_asset WHERE id IN (%s) ORDER BY id
                """.formatted(placeholders) + (lock ? " FOR UPDATE" : "");
        var values = new LinkedHashMap<Long, BusinessMediaAsset>();
        jdbc.query(sql, (rs, row) -> map(rs), ordered.toArray()).forEach(value -> values.put(value.id(), value));
        return Map.copyOf(values);
    }

    /** 仅续租仍有效且未绑定的临时对象。 */
    public void renewTemporary(Long mediaId, LocalDateTime now, LocalDateTime renewedUntil) {
        int affected = jdbc.update("""
                UPDATE business_media_asset SET expires_at=?
                WHERE id=? AND status='TEMPORARY' AND owner_type IS NULL AND owner_id IS NULL AND expires_at>?
                """, Timestamp.valueOf(renewedUntil), mediaId, Timestamp.valueOf(now));
        if (affected != 1) {
            throw BusinessException.conflict("BUSINESS_MEDIA_ALREADY_BOUND", "经营媒体状态已变化，请重新加载");
        }
    }

    /** 将有效临时对象绑定到申请，绑定事实与命令幂等结果共享本地事务。 */
    public void bindTemporary(Long mediaId, Long applicationId, int sortOrder, LocalDateTime now) {
        int affected = jdbc.update("""
                UPDATE business_media_asset
                SET status='BOUND',owner_type='MERCHANT_APPLICATION',owner_id=?,sort_order=?,bound_at=?,expires_at=NULL
                WHERE id=? AND status='TEMPORARY' AND owner_type IS NULL AND owner_id IS NULL AND expires_at>?
                """, applicationId, sortOrder, Timestamp.valueOf(now), mediaId, Timestamp.valueOf(now));
        if (affected != 1) {
            throw BusinessException.conflict("BUSINESS_MEDIA_ALREADY_BOUND", "经营媒体状态已变化，请重新加载");
        }
    }

    /** 相同申请重复绑定只刷新经营图顺序，不改写绑定时间和所有权。 */
    public void updateApplicationSort(Long mediaId, Long applicationId, int sortOrder) {
        int affected = jdbc.update("""
                UPDATE business_media_asset SET sort_order=?
                WHERE id=? AND status='BOUND' AND owner_type='MERCHANT_APPLICATION' AND owner_id=?
                """, sortOrder, mediaId, applicationId);
        if (affected != 1) {
            throw BusinessException.conflict("BUSINESS_MEDIA_ALREADY_BOUND", "经营媒体状态已变化，请重新加载");
        }
    }

    /** 按用途与顺序锁定已归属指定商品的券媒体。 */
    public List<BusinessMediaAsset> findVoucherBound(Long productId, boolean lock) {
        String sql = """
                SELECT id,uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,
                       mime_type,byte_size,width,height,owner_type,owner_id,sort_order,expires_at
                FROM business_media_asset
                WHERE status='BOUND' AND owner_type='VOUCHER_PRODUCT' AND owner_id=?
                  AND purpose IN ('VOUCHER_COVER','VOUCHER_DETAIL')
                ORDER BY purpose='VOUCHER_COVER' DESC,sort_order,id
                """ + (lock ? " FOR UPDATE" : "");
        return jdbc.query(sql, (rs, row) -> map(rs), productId);
    }

    /** 把当前账号拥有的有效临时券媒体绑定到商品。 */
    public void bindVoucherTemporary(Long mediaId, Long accountId, Long productId,
            BusinessMediaPurpose purpose, int sortOrder, LocalDateTime now) {
        int affected = jdbc.update("""
                UPDATE business_media_asset
                SET status='BOUND',owner_type='VOUCHER_PRODUCT',owner_id=?,sort_order=?,bound_at=?,expires_at=NULL
                WHERE id=? AND uploader_merchant_account_id=? AND purpose=?
                  AND status='TEMPORARY' AND owner_type IS NULL AND owner_id IS NULL AND expires_at>?
                """, productId, sortOrder, Timestamp.valueOf(now), mediaId, accountId,
                purpose.name(), Timestamp.valueOf(now));
        if (affected != 1) {
            throw BusinessException.conflict("BUSINESS_MEDIA_ALREADY_BOUND", "券媒体状态已变化，请重新加载");
        }
    }

    /** 相同商品重用既有券媒体时只刷新业务内顺序。 */
    public void updateVoucherSort(Long mediaId, Long productId,
            BusinessMediaPurpose purpose, int sortOrder) {
        int affected = jdbc.update("""
                UPDATE business_media_asset SET sort_order=?
                WHERE id=? AND purpose=? AND status='BOUND'
                  AND owner_type='VOUCHER_PRODUCT' AND owner_id=?
                """, sortOrder, mediaId, purpose.name(), productId);
        if (affected != 1) {
            throw BusinessException.conflict("BUSINESS_MEDIA_ALREADY_BOUND", "券媒体状态已变化，请重新加载");
        }
    }

    /** 商品提交新引用后把移除媒体推进到对象清理重试状态。 */
    public void releaseVoucher(Long mediaId, Long productId, LocalDateTime now) {
        int affected = jdbc.update("""
                UPDATE business_media_asset SET status='DELETED',deleted_at=?,expires_at=?
                WHERE id=? AND status='BOUND' AND owner_type='VOUCHER_PRODUCT' AND owner_id=?
                """, Timestamp.valueOf(now), Timestamp.valueOf(now), mediaId, productId);
        if (affected != 1) {
            throw BusinessException.conflict("MEDIA_BINDING_CHANGED", "团购商品媒体状态已变化");
        }
    }

    /** 商品本地事务失败后把本次新绑定媒体恢复为临时状态。 */
    public void restoreVoucherTemporary(Long mediaId, Long accountId, Long productId,
            LocalDateTime expiresAt) {
        int affected = jdbc.update("""
                UPDATE business_media_asset
                SET status='TEMPORARY',owner_type=NULL,owner_id=NULL,sort_order=NULL,bound_at=NULL,expires_at=?
                WHERE id=? AND uploader_merchant_account_id=? AND status='BOUND'
                  AND owner_type='VOUCHER_PRODUCT' AND owner_id=?
                """, Timestamp.valueOf(expiresAt), mediaId, accountId, productId);
        if (affected != 1) {
            throw BusinessException.conflict("MEDIA_BINDING_CHANGED", "团购商品媒体状态已变化");
        }
    }

    /** 首次商品媒体准备时创建串行化占位。 */
    public void claimVoucherBinding(Long productId, String operationId, Long accountId) {
        jdbc.update("""
                INSERT IGNORE INTO business_media_voucher_binding_state(
                  product_id,operation_id,merchant_account_id,previous_detail_media_ids,
                  target_detail_media_ids,state)
                VALUES (?,?,?,'[]','[]','PREPARED')
                """, productId, operationId, accountId);
    }

    /** 锁定商品媒体恢复状态。 */
    public Optional<VoucherBindingState> lockVoucherBinding(Long productId) {
        return jdbc.query("""
                SELECT product_id,operation_id,merchant_account_id,previous_cover_media_id,
                       previous_detail_media_ids,target_cover_media_id,target_detail_media_ids,state
                FROM business_media_voucher_binding_state WHERE product_id=? FOR UPDATE
                """, (rs, row) -> voucherBinding(rs), productId).stream().findFirst();
    }

    /** 无锁读取商品媒体恢复状态。 */
    public Optional<VoucherBindingState> findVoucherBinding(Long productId) {
        return jdbc.query("""
                SELECT product_id,operation_id,merchant_account_id,previous_cover_media_id,
                       previous_detail_media_ids,target_cover_media_id,target_detail_media_ids,state
                FROM business_media_voucher_binding_state WHERE product_id=?
                """, (rs, row) -> voucherBinding(rs), productId).stream().findFirst();
    }

    /** 保存商品媒体准备快照。 */
    public void saveVoucherPrepared(Long productId, String operationId, Long accountId,
            Long previousCoverId, String previousDetails, Long targetCoverId, String targetDetails) {
        jdbc.update("""
                INSERT INTO business_media_voucher_binding_state(
                  product_id,operation_id,merchant_account_id,previous_cover_media_id,
                  previous_detail_media_ids,target_cover_media_id,target_detail_media_ids,state)
                VALUES (?,?,?,?,?,?,?,'PREPARED')
                ON DUPLICATE KEY UPDATE operation_id=VALUES(operation_id),
                  merchant_account_id=VALUES(merchant_account_id),
                  previous_cover_media_id=VALUES(previous_cover_media_id),
                  previous_detail_media_ids=VALUES(previous_detail_media_ids),
                  target_cover_media_id=VALUES(target_cover_media_id),
                  target_detail_media_ids=VALUES(target_detail_media_ids),state='PREPARED'
                """, productId, operationId, accountId, previousCoverId, previousDetails,
                targetCoverId, targetDetails);
    }

    /** 只允许预期商品媒体操作推进恢复状态。 */
    public void updateVoucherBindingState(Long productId, String operationId, String from, String to) {
        int affected = jdbc.update("""
                UPDATE business_media_voucher_binding_state SET state=?
                WHERE product_id=? AND operation_id=? AND state=?
                """, to, productId, operationId, from);
        if (affected != 1) {
            throw BusinessException.conflict("MEDIA_BINDING_CHANGED", "团购商品媒体操作状态已变化");
        }
    }

    /** 将当前账号拥有的有效临时头像绑定到商户账号。 */
    public void bindMerchantAvatarTemporary(Long accountId, Long mediaId, LocalDateTime now) {
        int affected = jdbc.update("""
                UPDATE business_media_asset
                SET status='BOUND',owner_type='MERCHANT_ACCOUNT',owner_id=?,sort_order=0,bound_at=?,expires_at=NULL
                WHERE id=? AND uploader_merchant_account_id=? AND purpose='MERCHANT_AVATAR'
                  AND status='TEMPORARY' AND owner_type IS NULL AND owner_id IS NULL AND expires_at>?
                """, accountId, Timestamp.valueOf(now), mediaId, accountId, Timestamp.valueOf(now));
        if (affected != 1) {
            throw BusinessException.conflict("MERCHANT_ACCOUNT_CONFLICT", "账号头像已发生变化");
        }
    }

    /** 在merchant已提交账号引用后，把仍属于该账号的旧头像推进为待清理状态。 */
    public void releaseMerchantAvatar(Long accountId, Long mediaId, LocalDateTime now) {
        int affected = jdbc.update("""
                UPDATE business_media_asset SET status='DELETED',deleted_at=?,expires_at=?
                WHERE id=? AND purpose='MERCHANT_AVATAR' AND status='BOUND'
                  AND owner_type='MERCHANT_ACCOUNT' AND owner_id=?
                """, Timestamp.valueOf(now), Timestamp.valueOf(now), mediaId, accountId);
        if (affected != 1) {
            throw BusinessException.conflict("MERCHANT_ACCOUNT_CONFLICT", "账号头像已发生变化");
        }
    }

    /** 锁定媒体并把当前账号拥有的临时状态幂等推进到已删除。 */
    public DeleteDecision deleteTemporary(Long accountId, Long mediaId, LocalDateTime now) {
        return transactions.execute(status -> {
            var rows = jdbc.query("""
                    SELECT id,uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,
                           mime_type,byte_size,width,height,owner_type,owner_id,sort_order,expires_at
                    FROM business_media_asset WHERE id=? FOR UPDATE
                    """, (rs, row) -> map(rs), mediaId);
            if (rows.isEmpty()) {
                throw BusinessException.notFound("BUSINESS_MEDIA_NOT_FOUND", "经营媒体不存在");
            }
            BusinessMediaAsset asset = rows.getFirst();
            if (!accountId.equals(asset.uploaderMerchantAccountId())) {
                throw BusinessException.forbidden("BUSINESS_MEDIA_NOT_OWNED", "经营媒体不属于当前商户");
            }
            if (asset.status() == BusinessMediaStatus.DELETED) return new DeleteDecision(asset, false);
            if (asset.status() != BusinessMediaStatus.TEMPORARY) {
                throw BusinessException.conflict("BUSINESS_MEDIA_ALREADY_BOUND", "经营媒体已绑定业务，不能删除");
            }
            int affected = jdbc.update("""
                    UPDATE business_media_asset SET status='DELETED',deleted_at=?,expires_at=?
                    WHERE id=? AND uploader_merchant_account_id=? AND status='TEMPORARY'
                    """, Timestamp.valueOf(now), Timestamp.valueOf(now), mediaId, accountId);
            if (affected != 1) {
                throw BusinessException.conflict("BUSINESS_MEDIA_ALREADY_BOUND", "经营媒体状态已变化，请重新加载");
            }
            return new DeleteDecision(asset, true);
        });
    }

    /** 物理对象删除成功后清除重试标记。 */
    public void confirmObjectDeleted(Long mediaId) {
        jdbc.update("UPDATE business_media_asset SET expires_at=NULL WHERE id=? AND status='DELETED'", mediaId);
    }

    /** 按到期时间有限读取临时经营媒体；调用方用条件更新确认仍可清理。 */
    public List<BusinessMediaAsset> findExpiredTemporary(LocalDateTime now, int limit) {
        return jdbc.query("""
                SELECT id,uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,
                       mime_type,byte_size,width,height,owner_type,owner_id,sort_order,expires_at
                FROM business_media_asset
                WHERE status='TEMPORARY' AND expires_at<=? AND purpose NOT IN ('LICENSE','GALLERY')
                ORDER BY expires_at,id LIMIT ?
                """, (rs, row) -> map(rs), Timestamp.valueOf(now), limit);
    }

    /** 仅把仍过期且未绑定的经营媒体推进到对象清理重试状态。 */
    public boolean markExpiredTemporary(Long mediaId, LocalDateTime now) {
        return jdbc.update("""
                UPDATE business_media_asset SET status='DELETED',deleted_at=?
                WHERE id=? AND status='TEMPORARY' AND owner_type IS NULL AND owner_id IS NULL AND expires_at<=?
                  AND purpose NOT IN ('LICENSE','GALLERY')
                """, Timestamp.valueOf(now), mediaId, Timestamp.valueOf(now)) == 1;
    }

    /** 有限读取尚未确认对象删除成功的经营媒体。 */
    public List<BusinessMediaAsset> findPendingObjectCleanup(int limit) {
        return jdbc.query("""
                SELECT id,uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,
                       mime_type,byte_size,width,height,owner_type,owner_id,sort_order,expires_at
                FROM business_media_asset
                WHERE status='DELETED' AND expires_at IS NOT NULL
                ORDER BY expires_at,id LIMIT ?
                """, (rs, row) -> map(rs), limit);
    }

    private BusinessMediaAsset map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp expiry = rs.getTimestamp("expires_at");
        Number owner = (Number) rs.getObject("owner_id");
        Number sort = (Number) rs.getObject("sort_order");
        return new BusinessMediaAsset(
                rs.getLong("id"), rs.getLong("uploader_merchant_account_id"),
                BusinessMediaPurpose.valueOf(rs.getString("purpose")),
                BusinessMediaStatus.valueOf(rs.getString("status")), rs.getString("bucket_name"),
                rs.getString("object_key"), rs.getString("original_filename"), rs.getString("mime_type"),
                rs.getLong("byte_size"), rs.getInt("width"), rs.getInt("height"), rs.getString("owner_type"),
                owner == null ? null : owner.longValue(), sort == null ? null : sort.intValue(),
                expiry == null ? null : expiry.toLocalDateTime());
    }

    private VoucherBindingState voucherBinding(java.sql.ResultSet rs) throws java.sql.SQLException {
        Number previousCover = (Number) rs.getObject("previous_cover_media_id");
        Number targetCover = (Number) rs.getObject("target_cover_media_id");
        return new VoucherBindingState(rs.getLong("product_id"), rs.getString("operation_id"),
                rs.getLong("merchant_account_id"),
                previousCover == null ? null : previousCover.longValue(),
                rs.getString("previous_detail_media_ids"),
                targetCover == null ? null : targetCover.longValue(),
                rs.getString("target_detail_media_ids"), rs.getString("state"));
    }

    /** 删除状态提交后是否需要调用对象存储。 */
    public record DeleteDecision(BusinessMediaAsset asset, boolean deleteObject) {}
    public record VoucherBindingState(Long productId, String operationId, Long merchantAccountId,
            Long previousCoverMediaId, String previousDetailMediaIds,
            Long targetCoverMediaId, String targetDetailMediaIds, String state) {}
}
