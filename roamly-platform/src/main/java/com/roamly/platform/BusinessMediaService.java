package com.roamly.platform;

import com.roamly.api.merchant.MerchantAuthority;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/** 协调商户权威身份、platform元数据和S3对象，不跨服务写业务表。 */
@Slf4j
@Service
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class BusinessMediaService {
    private final BusinessMediaRepository repository;
    private final BusinessImageInspector inspector;
    private final ObjectStoragePort storage;
    private final Clock clock;
    private final long retentionHours;

    public BusinessMediaService(BusinessMediaRepository repository, BusinessImageInspector inspector,
            ObjectStoragePort storage, Clock clock, S3StorageProperties properties) {
        this.repository = repository;
        this.inspector = inspector;
        this.storage = storage;
        this.clock = clock;
        retentionHours = properties.getTemporaryRetentionHours();
        if (retentionHours <= 0) throw new IllegalArgumentException("经营媒体临时保留时间必须大于0小时");
    }

    /** 在事务外写对象，再以短本地事务保存临时媒体；数据库失败时补偿删除对象。 */
    public BusinessMediaView upload(MerchantAuthority authority, MultipartFile file, String purposeValue) {
        BusinessMediaPurpose purpose = parsePurpose(purposeValue);
        requireUploader(authority, purpose);
        BusinessImageInspector.ImageMetadata image = inspector.inspect(file);
        Long accountId = parseId(authority.id(), "merchantAccountId");
        String objectKey = newObjectKey(purpose, accountId, image.extension());
        try {
            storage.put(objectKey, image.mimeType(), image.content());
        } catch (ObjectStorageException exception) {
            throw unavailable(exception);
        }
        try {
            LocalDateTime expiresAt = LocalDateTime.now(clock).plusHours(retentionHours);
            var saved = repository.insertTemporary(new BusinessMediaAsset(
                    null, accountId, purpose, BusinessMediaStatus.TEMPORARY, storage.bucketName(), objectKey,
                    image.originalFilename(), image.mimeType(), image.content().length, image.width(), image.height(),
                    null, null, null, expiresAt));
            log.info("[商户经营媒体] 临时图片上传成功，merchantAccountId={}，mediaId={}，purpose={}",
                    accountId, saved.id(), purpose);
            return toView(saved);
        } catch (RuntimeException exception) {
            deleteQuietly(objectKey);
            throw exception;
        }
    }

    /** 幂等推进临时媒体为已删除，提交后再清理S3对象。 */
    public void deleteTemporary(MerchantAuthority authority, Long mediaId) {
        Long accountId = parseId(authority.id(), "merchantAccountId");
        var decision = repository.deleteTemporary(accountId, mediaId, LocalDateTime.now(clock));
        if (!decision.deleteObject()) return;
        try {
            storage.delete(decision.asset().objectKey());
            repository.confirmObjectDeleted(mediaId);
        } catch (ObjectStorageException exception) {
            log.warn("[商户经营媒体] 对象删除失败，将保留数据库重试标记，mediaId={}", mediaId);
        }
    }

    /** 校验当前商户所有权和生命周期后读取私有对象。 */
    public BusinessMediaContent read(MerchantAuthority authority, Long mediaId) {
        Long accountId = parseId(authority.id(), "merchantAccountId");
        BusinessMediaAsset asset = repository.find(mediaId)
                .orElseThrow(() -> BusinessException.notFound("BUSINESS_MEDIA_NOT_FOUND", "经营媒体不存在"));
        if (asset.status() == BusinessMediaStatus.BOUND && "VOUCHER_PRODUCT".equals(asset.ownerType())) {
            throw new BusinessException(503, "PRODUCT_AUTH_SERVICE_UNAVAILABLE", "商品权限服务暂不可用");
        }
        if (!accountId.equals(asset.uploaderMerchantAccountId())) {
            throw BusinessException.forbidden("BUSINESS_MEDIA_NOT_OWNED", "经营媒体不属于当前商户");
        }
        assertReadable(asset);
        try {
            var object = storage.get(asset.objectKey());
            return new BusinessMediaContent(object.content(), asset.mimeType(), asset.originalFilename());
        } catch (ObjectStorageException exception) {
            throw unavailable(exception);
        }
    }

    private void requireUploader(MerchantAuthority authority, BusinessMediaPurpose purpose) {
        if (purpose == BusinessMediaPurpose.MERCHANT_AVATAR) return;
        if (purpose == BusinessMediaPurpose.LICENSE || purpose == BusinessMediaPurpose.GALLERY) {
            if (!authority.role().equals("VISITOR")) {
                throw BusinessException.forbidden("MERCHANT_FORBIDDEN", "仅游客可维护入驻资料");
            }
            if (!authority.status().equals("NOT_APPLIED") && !authority.status().equals("REJECTED")) {
                throw BusinessException.conflict("MERCHANT_APPLICATION_NOT_EDITABLE", "当前入驻状态不可上传经营媒体");
            }
            return;
        }
        if (!authority.status().equals("ACTIVE") || authority.shopId() == null) {
            throw BusinessException.forbidden("MERCHANT_ACTIVATION_REQUIRED", "商户账号尚未激活");
        }
        if (!authority.role().equals("TENANT") && !authority.role().equals("MANAGER")) {
            throw BusinessException.forbidden("MERCHANT_FORBIDDEN", "当前角色无权管理团购券");
        }
    }

    private void assertReadable(BusinessMediaAsset asset) {
        if (asset.status() == BusinessMediaStatus.DELETED) {
            throw BusinessException.notFound("BUSINESS_MEDIA_NOT_FOUND", "经营媒体不存在");
        }
        if (asset.status() == BusinessMediaStatus.TEMPORARY
                && (asset.expiresAt() == null || !asset.expiresAt().isAfter(LocalDateTime.now(clock)))) {
            throw BusinessException.conflict("BUSINESS_MEDIA_EXPIRED", "临时经营媒体已过期");
        }
    }

    private BusinessMediaPurpose parsePurpose(String value) {
        try {
            return BusinessMediaPurpose.valueOf(value == null ? "" : value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw BusinessException.badRequest("BUSINESS_MEDIA_INVALID_TYPE", "经营媒体用途不支持");
        }
    }

    private String newObjectKey(BusinessMediaPurpose purpose, Long accountId, String extension) {
        LocalDate today = LocalDate.now(clock);
        return purposeDirectory(purpose) + "/" + accountId + "/" + today.getYear() + "/"
                + String.format("%02d", today.getMonthValue()) + "/" + UUID.randomUUID() + "." + extension;
    }

    private String purposeDirectory(BusinessMediaPurpose purpose) {
        return switch (purpose) {
            case MERCHANT_AVATAR -> "avatar";
            case LICENSE -> "onboarding/license";
            case GALLERY -> "onboarding/gallery";
            case VOUCHER_COVER -> "voucher/cover";
            case VOUCHER_DETAIL -> "voucher/detail";
        };
    }

    private BusinessMediaView toView(BusinessMediaAsset asset) {
        return new BusinessMediaView(asset.id().toString(), asset.purpose(), asset.purpose().label(),
                asset.originalFilename(), asset.mimeType(), asset.byteSize(), asset.width(), asset.height(),
                "/v1/merchant/business-media/images/" + asset.id() + "/content", asset.expiresAt());
    }

    private Long parseId(String value, String field) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ID", field + "必须是正整数字符串");
        }
    }

    private void deleteQuietly(String objectKey) {
        try {
            storage.delete(objectKey);
        } catch (ObjectStorageException exception) {
            log.warn("[商户经营媒体] 元数据失败后的对象补偿删除失败");
        }
    }

    private BusinessException unavailable(ObjectStorageException cause) {
        return new BusinessException(503, "OBJECT_STORAGE_UNAVAILABLE", "对象存储暂不可用", cause);
    }

    /** 私有内容和权威响应元数据。 */
    public record BusinessMediaContent(byte[] content, String mimeType, String filename) {
        public BusinessMediaContent {
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }
}
