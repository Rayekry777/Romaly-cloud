package com.roamly.platform;

import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.api.platform.BusinessMediaSummary;
import com.roamly.api.platform.MerchantAvatarBindingCommand;
import com.roamly.api.platform.MerchantAvatarBindingSnapshot;
import com.roamly.api.platform.VoucherMediaQuery;
import com.roamly.api.platform.VoucherMediaSnapshot;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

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
    private final JdbcCommandDeduplication commands;
    private final JsonMapper json = JsonMapper.builder().build();

    public BusinessMediaService(BusinessMediaRepository repository, BusinessImageInspector inspector,
            ObjectStoragePort storage, Clock clock, S3StorageProperties properties,
            JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.repository = repository;
        this.inspector = inspector;
        this.storage = storage;
        this.clock = clock;
        retentionHours = properties.getTemporaryRetentionHours();
        commands = new JdbcCommandDeduplication(jdbc, transactions);
        if (retentionHours <= 0) throw new IllegalArgumentException("经营媒体临时保留时间必须大于0小时");
    }

    /** 校验入驻草稿引用并续租临时对象；重复命令返回首次成功快照。 */
    public ApplicationMediaSnapshot validateAndRenewApplication(
            String caller, String idempotencyKey, ApplicationMediaCommand command) {
        return execute(caller, "MEDIA_APPLICATION_RENEW", idempotencyKey, command, () -> {
            var context = context(command);
            LocalDateTime now = LocalDateTime.now(clock);
            Map<Long, BusinessMediaAsset> assets = loadReferences(context.references(), true);
            validate(context, assets, now);
            LocalDateTime renewedUntil = now.plusHours(retentionHours);
            for (MediaReference reference : context.references()) {
                BusinessMediaAsset asset = assets.get(reference.id());
                if (asset.status() == BusinessMediaStatus.TEMPORARY) {
                    repository.renewTemporary(asset.id(), now, renewedUntil);
                }
            }
            return snapshot(context, loadIds(context.ids(), false));
        });
    }

    /** 原子绑定营业执照和有序经营图；只接受同一申请的安全重放。 */
    public ApplicationMediaSnapshot bindApplication(
            String caller, String idempotencyKey, ApplicationMediaCommand command) {
        return execute(caller, "MEDIA_APPLICATION_BIND", idempotencyKey, command, () -> {
            var context = context(command);
            LocalDateTime now = LocalDateTime.now(clock);
            Map<Long, BusinessMediaAsset> assets = loadReferences(context.references(), true);
            validate(context, assets, now);
            for (MediaReference reference : context.references()) {
                BusinessMediaAsset asset = assets.get(reference.id());
                if (asset.status() == BusinessMediaStatus.TEMPORARY) {
                    repository.bindTemporary(asset.id(), context.applicationId(), reference.sortOrder(), now);
                } else {
                    repository.updateApplicationSort(asset.id(), context.applicationId(), reference.sortOrder());
                }
            }
            return snapshot(context, loadIds(context.ids(), false));
        });
    }

    /** 返回申请快照引用的权威媒体摘要，不暴露S3对象信息。 */
    public ApplicationMediaSnapshot applicationSnapshot(ApplicationMediaCommand command) {
        var context = context(command);
        Map<Long, BusinessMediaAsset> assets = loadReferences(context.references(), false);
        validate(context, assets, LocalDateTime.now(clock));
        return snapshot(context, assets);
    }

    /** 准备商户头像替换：只绑定新头像，旧头像必须等merchant账号引用提交后再释放。 */
    public MerchantAvatarBindingSnapshot prepareMerchantAvatar(
            String caller, String idempotencyKey, MerchantAvatarBindingCommand command) {
        return executeAvatar(caller, "MEDIA_MERCHANT_AVATAR_PREPARE", idempotencyKey, command, () -> {
            AvatarContext context = avatarContext(command);
            LocalDateTime now = LocalDateTime.now(clock);
            BusinessMediaAsset asset = repository.findAll(List.of(context.mediaId()), true)
                    .get(context.mediaId());
            validateTemporaryAvatar(context.accountId(), asset, now);
            repository.bindMerchantAvatarTemporary(context.accountId(), context.mediaId(), now);
            BusinessMediaAsset bound = repository.find(context.mediaId())
                    .orElseThrow(() -> new IllegalStateException("头像绑定结果缺失"));
            return avatarSnapshot(context, bound);
        });
    }

    /** merchant账号引用提交后释放旧头像；对象删除失败保留数据库重试标记。 */
    public MerchantAvatarBindingSnapshot releasePreviousMerchantAvatar(
            String caller, String idempotencyKey, MerchantAvatarBindingCommand command) {
        MerchantAvatarBindingSnapshot result = executeAvatar(
                caller, "MEDIA_MERCHANT_AVATAR_RELEASE", idempotencyKey, command, () -> {
                    AvatarContext context = avatarContext(command);
                    List<Long> ids = context.previousMediaId() == null
                            ? List.of(context.mediaId())
                            : List.of(context.mediaId(), context.previousMediaId());
                    Map<Long, BusinessMediaAsset> assets = repository.findAll(ids, true);
                    BusinessMediaAsset current = assets.get(context.mediaId());
                    validateBoundAvatar(context.accountId(), current);
                    if (context.previousMediaId() != null
                            && !context.previousMediaId().equals(context.mediaId())) {
                        BusinessMediaAsset previous = assets.get(context.previousMediaId());
                        if (isOwnedBoundAvatar(context.accountId(), previous)) {
                            repository.releaseMerchantAvatar(
                                    context.accountId(), context.previousMediaId(), LocalDateTime.now(clock));
                        }
                    }
                    return avatarSnapshot(context, current);
                });
        retryReleasedAvatarObject(result.previousMediaId());
        return result;
    }

    /** 只读取归属于指定申请且已绑定的营业执照或经营图片。 */
    public BusinessMediaContent readApplicationContent(String applicationIdValue, String mediaIdValue) {
        Long applicationId = parseId(applicationIdValue, "applicationId");
        Long mediaId = parseId(mediaIdValue, "mediaId");
        BusinessMediaAsset asset = repository.find(mediaId)
                .orElseThrow(() -> BusinessException.notFound("BUSINESS_MEDIA_NOT_FOUND", "经营媒体不存在"));
        if (asset.status() != BusinessMediaStatus.BOUND
                || !"MERCHANT_APPLICATION".equals(asset.ownerType())
                || !applicationId.equals(asset.ownerId())
                || !Set.of(BusinessMediaPurpose.LICENSE, BusinessMediaPurpose.GALLERY).contains(asset.purpose())) {
            throw BusinessException.notFound("BUSINESS_MEDIA_NOT_FOUND", "经营媒体不存在");
        }
        try {
            var object = storage.get(asset.objectKey());
            return new BusinessMediaContent(object.content(), asset.mimeType(), asset.originalFilename());
        } catch (ObjectStorageException exception) {
            throw unavailable(exception);
        }
    }

    /** 只读取已绑定到指定券的封面或详情图片，不判断商品业务状态。 */
    public BusinessMediaContent readVoucherContent(String productIdValue, String mediaIdValue) {
        Long productId = parseId(productIdValue, "productId");
        Long mediaId = parseId(mediaIdValue, "mediaId");
        BusinessMediaAsset asset = repository.find(mediaId)
                .orElseThrow(() -> BusinessException.notFound(
                        "VOUCHER_MEDIA_NOT_FOUND", "团购商品图片不存在"));
        if (asset.status() != BusinessMediaStatus.BOUND
                || !"VOUCHER_PRODUCT".equals(asset.ownerType())
                || !productId.equals(asset.ownerId())
                || !Set.of(BusinessMediaPurpose.VOUCHER_COVER,
                        BusinessMediaPurpose.VOUCHER_DETAIL).contains(asset.purpose())) {
            throw BusinessException.notFound("VOUCHER_MEDIA_NOT_FOUND", "团购商品图片不存在");
        }
        try {
            var object = storage.get(asset.objectKey());
            return new BusinessMediaContent(object.content(), asset.mimeType(), asset.originalFilename());
        } catch (ObjectStorageException exception) {
            throw unavailable(exception);
        }
    }

    /** 校验券媒体已绑定到指定商品，并按商品事实中的封面与详情顺序返回摘要。 */
    public VoucherMediaSnapshot voucherSnapshot(String productIdValue, VoucherMediaQuery query) {
        Long productId = parseId(productIdValue, "productId");
        Long coverId = query.coverMediaId() == null ? null : parseId(query.coverMediaId(), "coverMediaId");
        List<Long> detailIds = query.detailMediaIds().stream()
                .map(value -> parseId(value, "detailMediaIds")).toList();
        var distinct = new LinkedHashSet<Long>();
        if (coverId != null) distinct.add(coverId);
        for (Long detailId : detailIds) {
            if (!distinct.add(detailId)) {
                throw BusinessException.badRequest("VOUCHER_MEDIA_INVALID", "团购商品媒体不能重复引用");
            }
        }
        Map<Long, BusinessMediaAsset> assets = repository.findAll(List.copyOf(distinct), false);
        if (assets.size() != distinct.size()) {
            throw BusinessException.notFound("VOUCHER_MEDIA_NOT_FOUND", "团购商品图片不存在");
        }
        BusinessMediaSummary cover = coverId == null ? null
                : voucherSummary(requireVoucherAsset(assets.get(coverId), productId,
                        BusinessMediaPurpose.VOUCHER_COVER));
        List<BusinessMediaSummary> details = detailIds.stream()
                .map(id -> voucherSummary(requireVoucherAsset(assets.get(id), productId,
                        BusinessMediaPurpose.VOUCHER_DETAIL)))
                .toList();
        return new VoucherMediaSnapshot(cover, details);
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

    private ApplicationMediaSnapshot execute(String caller, String type, String key,
            ApplicationMediaCommand command, java.util.function.Supplier<ApplicationMediaSnapshot> action) {
        try {
            String canonical = json.writeValueAsString(command);
            String fingerprint = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
            var result = commands.execute(caller, type, key, fingerprint, () -> json.valueToTree(action.get()));
            return json.treeToValue(result, ApplicationMediaSnapshot.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw BusinessException.conflict("BUSINESS_MEDIA_IDEMPOTENCY_CONFLICT", "幂等键已用于不同媒体命令");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private MerchantAvatarBindingSnapshot executeAvatar(String caller, String type, String key,
            MerchantAvatarBindingCommand command,
            java.util.function.Supplier<MerchantAvatarBindingSnapshot> action) {
        try {
            String canonical = json.writeValueAsString(command);
            String fingerprint = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
            var result = commands.execute(caller, type, key, fingerprint, () -> json.valueToTree(action.get()));
            return json.treeToValue(result, MerchantAvatarBindingSnapshot.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw BusinessException.conflict("BUSINESS_MEDIA_IDEMPOTENCY_CONFLICT", "幂等键已用于不同媒体命令");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private AvatarContext avatarContext(MerchantAvatarBindingCommand command) {
        return new AvatarContext(
                parseId(command.merchantAccountId(), "merchantAccountId"),
                parseId(command.mediaId(), "mediaId"),
                command.previousMediaId() == null ? null : parseId(command.previousMediaId(), "previousMediaId"));
    }

    private void validateTemporaryAvatar(Long accountId, BusinessMediaAsset asset, LocalDateTime now) {
        if (asset == null) {
            throw BusinessException.notFound("BUSINESS_MEDIA_NOT_FOUND", "经营媒体不存在");
        }
        if (!accountId.equals(asset.uploaderMerchantAccountId())) {
            throw BusinessException.forbidden("BUSINESS_MEDIA_NOT_OWNED", "经营媒体不属于当前商户");
        }
        if (asset.purpose() != BusinessMediaPurpose.MERCHANT_AVATAR) {
            throw BusinessException.badRequest("BUSINESS_MEDIA_INVALID_TYPE", "经营媒体用途与表单位置不匹配");
        }
        if (asset.status() != BusinessMediaStatus.TEMPORARY
                || asset.expiresAt() == null || !asset.expiresAt().isAfter(now)) {
            throw BusinessException.conflict("BUSINESS_MEDIA_EXPIRED", "临时商户头像已过期或不可用");
        }
    }

    private void validateBoundAvatar(Long accountId, BusinessMediaAsset asset) {
        if (!isOwnedBoundAvatar(accountId, asset)) {
            throw BusinessException.conflict("MERCHANT_ACCOUNT_CONFLICT", "账号头像已发生变化");
        }
    }

    private boolean isOwnedBoundAvatar(Long accountId, BusinessMediaAsset asset) {
        return asset != null && asset.status() == BusinessMediaStatus.BOUND
                && asset.purpose() == BusinessMediaPurpose.MERCHANT_AVATAR
                && "MERCHANT_ACCOUNT".equals(asset.ownerType())
                && accountId.equals(asset.ownerId());
    }

    private MerchantAvatarBindingSnapshot avatarSnapshot(AvatarContext context, BusinessMediaAsset asset) {
        var summary = new BusinessMediaSummary(asset.id().toString(), asset.purpose().name(), asset.purpose().label(),
                asset.originalFilename(), asset.mimeType(), asset.byteSize(), asset.width(), asset.height(),
                "/v1/merchant/business-media/images/" + asset.id() + "/content", asset.expiresAt());
        return new MerchantAvatarBindingSnapshot(summary,
                context.previousMediaId() == null ? null : context.previousMediaId().toString());
    }

    private void retryReleasedAvatarObject(String previousMediaId) {
        if (previousMediaId == null) return;
        Long mediaId = parseId(previousMediaId, "previousMediaId");
        BusinessMediaAsset asset = repository.find(mediaId).orElse(null);
        if (asset == null || asset.status() != BusinessMediaStatus.DELETED || asset.expiresAt() == null) return;
        try {
            storage.delete(asset.objectKey());
            repository.confirmObjectDeleted(mediaId);
        } catch (ObjectStorageException exception) {
            log.warn("[商户头像] 旧头像对象删除失败，将保留数据库重试标记，mediaId={}", mediaId);
        }
    }

    private ApplicationContext context(ApplicationMediaCommand command) {
        Long accountId = parseId(command.merchantAccountId(), "merchantAccountId");
        Long applicationId = parseId(command.applicationId(), "applicationId");
        Long licenseId = command.licenseMediaId() == null ? null : parseId(command.licenseMediaId(), "licenseMediaId");
        List<Long> galleryIds = command.galleryMediaIds().stream()
                .map(value -> parseId(value, "galleryMediaIds")).toList();
        var references = new ArrayList<MediaReference>();
        if (licenseId != null) references.add(new MediaReference(licenseId, BusinessMediaPurpose.LICENSE, 0));
        for (int index = 0; index < galleryIds.size(); index++) {
            references.add(new MediaReference(galleryIds.get(index), BusinessMediaPurpose.GALLERY, index));
        }
        Set<Long> distinct = new LinkedHashSet<>();
        for (MediaReference reference : references) {
            if (!distinct.add(reference.id())) {
                throw BusinessException.badRequest("MERCHANT_APPLICATION_INCOMPLETE", "经营媒体不能重复引用");
            }
        }
        return new ApplicationContext(accountId, applicationId, List.copyOf(references));
    }

    private Map<Long, BusinessMediaAsset> loadReferences(List<MediaReference> references, boolean lock) {
        return loadIds(references.stream().map(MediaReference::id).toList(), lock);
    }

    private Map<Long, BusinessMediaAsset> loadIds(List<Long> ids, boolean lock) {
        Map<Long, BusinessMediaAsset> assets = repository.findAll(ids, lock);
        if (assets.size() != ids.size()) {
            throw BusinessException.notFound("BUSINESS_MEDIA_NOT_FOUND", "经营媒体不存在");
        }
        return assets;
    }

    private void validate(ApplicationContext context, Map<Long, BusinessMediaAsset> assets, LocalDateTime now) {
        for (MediaReference reference : context.references()) {
            BusinessMediaAsset asset = assets.get(reference.id());
            if (asset == null) throw BusinessException.notFound("BUSINESS_MEDIA_NOT_FOUND", "经营媒体不存在");
            if (!context.accountId().equals(asset.uploaderMerchantAccountId())) {
                throw BusinessException.forbidden("BUSINESS_MEDIA_NOT_OWNED", "经营媒体不属于当前商户");
            }
            if (asset.purpose() != reference.purpose()) {
                throw BusinessException.badRequest("BUSINESS_MEDIA_INVALID_TYPE", "经营媒体用途与表单位置不匹配");
            }
            if (asset.status() == BusinessMediaStatus.DELETED) {
                throw BusinessException.notFound("BUSINESS_MEDIA_NOT_FOUND", "经营媒体不存在");
            }
            if (asset.status() == BusinessMediaStatus.TEMPORARY) {
                if (asset.expiresAt() == null || !asset.expiresAt().isAfter(now)) {
                    throw BusinessException.conflict("BUSINESS_MEDIA_EXPIRED", "临时经营媒体已过期");
                }
            } else if (asset.status() != BusinessMediaStatus.BOUND
                    || !"MERCHANT_APPLICATION".equals(asset.ownerType())
                    || !context.applicationId().equals(asset.ownerId())) {
                throw BusinessException.conflict("BUSINESS_MEDIA_ALREADY_BOUND", "经营媒体已绑定其他业务");
            }
        }
    }

    private ApplicationMediaSnapshot snapshot(ApplicationContext context, Map<Long, BusinessMediaAsset> assets) {
        var media = new ArrayList<BusinessMediaSummary>();
        for (MediaReference reference : context.references()) {
            BusinessMediaAsset asset = assets.get(reference.id());
            media.add(new BusinessMediaSummary(asset.id().toString(), asset.purpose().name(), asset.purpose().label(),
                    asset.originalFilename(), asset.mimeType(), asset.byteSize(), asset.width(), asset.height(),
                    "/v1/merchant/business-media/images/" + asset.id() + "/content", asset.expiresAt()));
        }
        return new ApplicationMediaSnapshot(media);
    }

    private BusinessMediaAsset requireVoucherAsset(BusinessMediaAsset asset, Long productId,
            BusinessMediaPurpose purpose) {
        if (asset == null || asset.status() != BusinessMediaStatus.BOUND
                || !"VOUCHER_PRODUCT".equals(asset.ownerType())
                || !productId.equals(asset.ownerId()) || asset.purpose() != purpose) {
            throw BusinessException.notFound("VOUCHER_MEDIA_NOT_FOUND", "团购商品图片不存在");
        }
        return asset;
    }

    private BusinessMediaSummary voucherSummary(BusinessMediaAsset asset) {
        return new BusinessMediaSummary(asset.id().toString(), asset.purpose().name(), asset.purpose().label(),
                asset.originalFilename(), asset.mimeType(), asset.byteSize(), asset.width(), asset.height(),
                "/v1/merchant/business-media/images/" + asset.id() + "/content", null);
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

    private record MediaReference(Long id, BusinessMediaPurpose purpose, int sortOrder) {}
    private record AvatarContext(Long accountId, Long mediaId, Long previousMediaId) {}
    private record ApplicationContext(Long accountId, Long applicationId, List<MediaReference> references) {
        private List<Long> ids() { return references.stream().map(MediaReference::id).toList(); }
    }
}
