package com.roamly.platform;

import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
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

    /** 按主键读取platform权威媒体元数据。 */
    public Optional<BusinessMediaAsset> find(Long mediaId) {
        return jdbc.query("""
                SELECT id,uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,
                       mime_type,byte_size,width,height,owner_type,owner_id,sort_order,expires_at
                FROM business_media_asset WHERE id=?
                """, (rs, row) -> map(rs), mediaId).stream().findFirst();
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

    /** 删除状态提交后是否需要调用对象存储。 */
    public record DeleteDecision(BusinessMediaAsset asset, boolean deleteObject) {}
}
