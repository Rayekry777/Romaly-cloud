package com.roamly.platform.service;

import com.roamly.platform.entity.ConsumerMediaAsset;
import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.exception.ObjectStorageException;
import com.roamly.platform.repository.ConsumerMediaRepository;
import com.roamly.platform.storage.ConsumerImageInspector;
import com.roamly.platform.storage.ObjectStoragePort;
import com.roamly.platform.vo.ConsumerMediaView;

import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.platform.ReviewMediaBindingCommand;
import com.roamly.api.platform.ReviewMediaBindingSnapshot;
import com.roamly.api.platform.ReviewMediaOperationCommand;
import com.roamly.api.platform.ReviewMediaSummary;
import com.roamly.api.platform.PostMediaQuery;
import com.roamly.api.platform.PostMediaSummary;
import com.roamly.api.platform.PostMediaBindingCommand;
import com.roamly.api.platform.PostMediaBindingSnapshot;
import com.roamly.api.platform.PostMediaOperationCommand;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 维护消费者媒体生命周期和可恢复的点评绑定协议。 */
@Slf4j
@Service
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class ConsumerMediaService {
    private static final int POST_BOUND_TYPE = 1;
    private static final int REVIEW_BOUND_TYPE = 2;
    private final ConsumerMediaRepository repository;
    private final ConsumerImageInspector inspector;
    private final ObjectStoragePort storage;
    private final Clock clock;
    private final long retentionHours;
    private final TransactionTemplate transactions;
    private final JdbcCommandDeduplication commands;
    private final JsonMapper json = JsonMapper.builder().build();

    public ConsumerMediaService(ConsumerMediaRepository repository, ConsumerImageInspector inspector,
            ObjectStoragePort storage, Clock clock, JdbcTemplate jdbc, PlatformTransactionManager manager,
            @Value("${ray.storage.temporary-retention-hours:24}") long retentionHours) {
        this.repository = repository;
        this.inspector = inspector;
        this.storage = storage;
        this.clock = clock;
        this.retentionHours = retentionHours;
        transactions = new TransactionTemplate(manager);
        commands = new JdbcCommandDeduplication(jdbc, manager);
        if (retentionHours <= 0) throw new IllegalArgumentException("临时媒体保留时间必须大于0小时");
    }

    /** 在事务外写S3，随后用短事务创建临时媒体；数据库失败会补偿对象。 */
    public ConsumerMediaView upload(ConsumerSummary consumer, MultipartFile file, String purposeValue) {
        Purpose purpose = parsePurpose(purposeValue);
        Long userId = parseId(consumer.id(), "userId");
        ConsumerImageInspector.ImageMetadata image = inspector.inspect(file);
        String path = newStoragePath(purpose, userId, image.extension());
        String objectKey = objectKey(path);
        try {
            storage.put(objectKey, image.mimeType(), image.content());
        } catch (ObjectStorageException exception) {
            throw unavailable(exception);
        }
        try {
            ConsumerMediaAsset saved = transactions.execute(status -> repository.insertTemporary(
                    new ConsumerMediaAsset(null, userId, path, image.mimeType(), image.content().length,
                            image.width(), image.height(), 0, null, null,
                            LocalDateTime.now(clock).plusHours(retentionHours))));
            log.info("[消费者媒体] 临时图片上传成功，userId={}，mediaId={}，purpose={}",
                    userId, saved.id(), purpose);
            return view(saved);
        } catch (RuntimeException exception) {
            deleteObjectQuietly(objectKey, null);
            throw exception;
        }
    }

    /** 保持单体的所有权、幂等删除和已绑定冲突语义。 */
    public void deleteTemporary(ConsumerSummary consumer, Long mediaId) {
        Long userId = parseId(consumer.id(), "userId");
        var decision = transactions.execute(status ->
                repository.deleteTemporary(userId, mediaId, LocalDateTime.now(clock)));
        if (decision == null || !decision.deleteObject()) return;
        deleteObjectQuietly(objectKey(decision.asset().storagePath()), mediaId);
    }

    /** 读取单体原先由静态资源处理器公开的消费者媒体路径。 */
    public PublicMediaContent readPublic(String storagePath) {
        ConsumerMediaAsset asset = repository.findByStoragePath(storagePath)
                .filter(value -> value.status() != 2)
                .orElseThrow(() -> BusinessException.notFound("MEDIA_NOT_FOUND", "媒体资源不存在"));
        try {
            ObjectStoragePort.StoredObject stored = storage.get(objectKey(asset.storagePath()));
            return new PublicMediaContent(stored.content(), asset.mimeType());
        } catch (ObjectStorageException exception) {
            throw unavailable(exception);
        }
    }

    /** 按content关系顺序返回现存媒体元数据，缺失引用与单体一样跳过。 */
    public List<PostMediaSummary> postSummaries(PostMediaQuery query) {
        List<Long> ids = query.mediaIds().stream().map(value -> parseId(value, "mediaId")).toList();
        if (new HashSet<>(ids).size() != ids.size()) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "mediaIds不能包含重复值");
        }
        Map<Long, ConsumerMediaAsset> assets = repository.findAll(ids, false);
        List<PostMediaSummary> result = new ArrayList<>();
        for (Long id : ids) {
            ConsumerMediaAsset asset = assets.get(id);
            if (asset != null) {
                result.add(new PostMediaSummary(Long.toString(asset.id()), asset.storagePath(),
                        asset.mimeType(), asset.width(), asset.height()));
            }
        }
        return List.copyOf(result);
    }

    /** 锁定完整目标集合并保存恢复快照；不删除当前点评的旧媒体。 */
    public ReviewMediaBindingSnapshot prepare(String caller, String idempotencyKey,
            ReviewMediaBindingCommand command) {
        return execute(caller, "MEDIA_REVIEW_PREPARE", idempotencyKey, command, () -> {
            Long reviewId = parseId(command.reviewId(), "reviewId");
            Long ownerUserId = parseId(command.ownerUserId(), "ownerUserId");
            List<Long> target = parseIds(command.mediaIds());
            repository.claimBinding(reviewId, command.operationId(), ownerUserId);
            var existing = repository.lockBinding(reviewId);
            if (existing.isPresent() && !existing.get().ownerUserId().equals(ownerUserId)) {
                throw BusinessException.forbidden("MEDIA_NOT_OWNED", "无权修改该点评的媒体资产");
            }
            if (existing.isPresent() && existing.get().state().equals("PREPARED")) {
                var state = existing.get();
                boolean ownPlaceholder = state.operationId().equals(command.operationId())
                        && state.ownerUserId().equals(ownerUserId)
                        && parseJsonIds(state.previousMediaIds()).isEmpty()
                        && parseJsonIds(state.targetMediaIds()).isEmpty();
                if (!ownPlaceholder && (!state.operationId().equals(command.operationId())
                        || !state.ownerUserId().equals(ownerUserId)
                        || !parseJsonIds(state.targetMediaIds()).equals(target))) {
                    throw BusinessException.conflict("MEDIA_BINDING_IN_PROGRESS",
                            "该点评已有未完成的媒体操作");
                }
                if (!ownPlaceholder) return snapshot(reviewId, command.operationId(), "PREPARED", target);
            }
            List<Long> previous = repository.findBoundToReview(reviewId, true).stream()
                    .map(ConsumerMediaAsset::id).toList();
            Map<Long, ConsumerMediaAsset> assets = repository.findAll(target, true);
            LocalDateTime now = LocalDateTime.now(clock);
            for (Long mediaId : target) validateTarget(assets.get(mediaId), ownerUserId, reviewId, now);
            Set<Long> previousSet = Set.copyOf(previous);
            for (Long mediaId : target) {
                if (!previousSet.contains(mediaId)) repository.bindTemporary(mediaId, ownerUserId, reviewId, now);
            }
            repository.savePrepared(reviewId, command.operationId(), ownerUserId,
                    json.writeValueAsString(previous), json.writeValueAsString(target));
            return snapshot(reviewId, command.operationId(), "PREPARED", target);
        });
    }

    /** merchant本地事务提交后确认目标集合，再在事务外清理被替换对象。 */
    public ReviewMediaBindingSnapshot commit(String caller, String idempotencyKey,
            ReviewMediaOperationCommand command) {
        ReviewMediaBindingSnapshot result = execute(caller, "MEDIA_REVIEW_COMMIT", idempotencyKey, command, () -> {
            Long reviewId = parseId(command.reviewId(), "reviewId");
            var state = requireOperation(repository.lockBinding(reviewId), command.operationId());
            List<Long> target = parseJsonIds(state.targetMediaIds());
            if (state.state().equals("COMMITTED")) return snapshot(reviewId, command.operationId(), "COMMITTED", target);
            if (!state.state().equals("PREPARED")) {
                throw BusinessException.conflict("MEDIA_BINDING_ROLLED_BACK", "点评媒体操作已回滚");
            }
            List<Long> previous = parseJsonIds(state.previousMediaIds());
            Set<Long> targets = Set.copyOf(target);
            LocalDateTime now = LocalDateTime.now(clock);
            for (Long mediaId : previous) {
                if (!targets.contains(mediaId)) repository.markDeleted(mediaId, reviewId, now);
            }
            repository.updateBindingState(reviewId, command.operationId(), "PREPARED", "COMMITTED");
            return snapshot(reviewId, command.operationId(), "COMMITTED", target);
        });
        cleanupRemoved(command);
        return result;
    }

    /** merchant本地事务失败时释放本次新增媒体，保留原绑定集合。 */
    public ReviewMediaBindingSnapshot rollback(String caller, String idempotencyKey,
            ReviewMediaOperationCommand command) {
        return execute(caller, "MEDIA_REVIEW_ROLLBACK", idempotencyKey, command, () -> {
            Long reviewId = parseId(command.reviewId(), "reviewId");
            var state = requireOperation(repository.lockBinding(reviewId), command.operationId());
            List<Long> previous = parseJsonIds(state.previousMediaIds());
            if (state.state().equals("ROLLED_BACK")) {
                return snapshot(reviewId, command.operationId(), "ROLLED_BACK", previous);
            }
            if (!state.state().equals("PREPARED")) {
                throw BusinessException.conflict("MEDIA_BINDING_COMMITTED", "点评媒体操作已提交");
            }
            Set<Long> previousSet = Set.copyOf(previous);
            LocalDateTime expiresAt = LocalDateTime.now(clock).plusHours(retentionHours);
            for (Long mediaId : parseJsonIds(state.targetMediaIds())) {
                if (!previousSet.contains(mediaId)) {
                    repository.restoreTemporary(mediaId, state.ownerUserId(), reviewId, expiresAt);
                }
            }
            repository.updateBindingState(reviewId, command.operationId(), "PREPARED", "ROLLED_BACK");
            return snapshot(reviewId, command.operationId(), "ROLLED_BACK", previous);
        });
    }

    /** 查询指定点评当前已提交或已准备的媒体摘要，不返回对象存储凭据。 */
    public ReviewMediaBindingSnapshot snapshot(ReviewMediaOperationCommand command) {
        Long reviewId = parseId(command.reviewId(), "reviewId");
        var state = requireOperation(repository.lockBinding(reviewId), command.operationId());
        List<Long> ids = state.state().equals("ROLLED_BACK")
                ? parseJsonIds(state.previousMediaIds()) : parseJsonIds(state.targetMediaIds());
        return snapshot(reviewId, command.operationId(), state.state(), ids);
    }

    /** 锁定完整动态媒体目标集合并保存恢复快照，不提前删除旧媒体。 */
    public PostMediaBindingSnapshot preparePost(String caller, String idempotencyKey,
            PostMediaBindingCommand command) {
        return executePost(caller, "MEDIA_POST_PREPARE", idempotencyKey, command, () -> {
            Long postId = parseId(command.postId(), "postId");
            Long ownerUserId = parseId(command.ownerUserId(), "ownerUserId");
            List<Long> target = parsePostIds(command.mediaIds());
            repository.claimPostBinding(postId, command.operationId(), ownerUserId);
            var existing = repository.lockPostBinding(postId);
            if (existing.isPresent() && !existing.get().ownerUserId().equals(ownerUserId)) {
                throw BusinessException.forbidden("MEDIA_NOT_OWNED", "无权修改该动态的媒体资产");
            }
            if (existing.isPresent() && existing.get().state().equals("PREPARED")) {
                var state = existing.get();
                boolean ownPlaceholder = state.operationId().equals(command.operationId())
                        && state.ownerUserId().equals(ownerUserId)
                        && parseJsonIds(state.previousMediaIds()).isEmpty()
                        && parseJsonIds(state.targetMediaIds()).isEmpty();
                if (!ownPlaceholder && (!state.operationId().equals(command.operationId())
                        || !state.ownerUserId().equals(ownerUserId)
                        || !parseJsonIds(state.targetMediaIds()).equals(target))) {
                    throw BusinessException.conflict("MEDIA_BINDING_IN_PROGRESS", "该动态已有未完成的媒体操作");
                }
                if (!ownPlaceholder) return postSnapshot(postId, command.operationId(), "PREPARED", target);
            }
            List<Long> previous = repository.findBoundToPost(postId, true).stream()
                    .map(ConsumerMediaAsset::id).toList();
            Map<Long, ConsumerMediaAsset> assets = repository.findAll(target, true);
            LocalDateTime now = LocalDateTime.now(clock);
            for (Long mediaId : target) validatePostTarget(assets.get(mediaId), ownerUserId, postId, now);
            Set<Long> previousSet = Set.copyOf(previous);
            for (Long mediaId : target) {
                if (!previousSet.contains(mediaId)) repository.bindTemporaryToPost(mediaId, ownerUserId, postId, now);
            }
            repository.savePostPrepared(postId, command.operationId(), ownerUserId,
                    json.writeValueAsString(previous), json.writeValueAsString(target));
            return postSnapshot(postId, command.operationId(), "PREPARED", target);
        });
    }

    /** content本地事务提交后确认动态媒体目标集合并清理被替换对象。 */
    public PostMediaBindingSnapshot commitPost(String caller, String idempotencyKey,
            PostMediaOperationCommand command) {
        PostMediaBindingSnapshot result = executePost(caller, "MEDIA_POST_COMMIT", idempotencyKey, command, () -> {
            Long postId = parseId(command.postId(), "postId");
            var state = requirePostOperation(repository.lockPostBinding(postId), command.operationId());
            List<Long> target = parseJsonIds(state.targetMediaIds());
            if (state.state().equals("COMMITTED")) return postSnapshot(postId, command.operationId(), "COMMITTED", target);
            if (!state.state().equals("PREPARED")) {
                throw BusinessException.conflict("MEDIA_BINDING_ROLLED_BACK", "动态媒体操作已回滚");
            }
            List<Long> previous = parseJsonIds(state.previousMediaIds());
            Set<Long> targets = Set.copyOf(target);
            LocalDateTime now = LocalDateTime.now(clock);
            for (Long mediaId : previous) {
                if (!targets.contains(mediaId)) repository.markPostMediaDeleted(mediaId, postId, now);
            }
            repository.updatePostBindingState(postId, command.operationId(), "PREPARED", "COMMITTED");
            return postSnapshot(postId, command.operationId(), "COMMITTED", target);
        });
        cleanupRemovedPost(command);
        return result;
    }

    /** content本地事务失败时释放动态本次新增媒体并保留旧集合。 */
    public PostMediaBindingSnapshot rollbackPost(String caller, String idempotencyKey,
            PostMediaOperationCommand command) {
        return executePost(caller, "MEDIA_POST_ROLLBACK", idempotencyKey, command, () -> {
            Long postId = parseId(command.postId(), "postId");
            var state = requirePostOperation(repository.lockPostBinding(postId), command.operationId());
            List<Long> previous = parseJsonIds(state.previousMediaIds());
            if (state.state().equals("ROLLED_BACK")) {
                return postSnapshot(postId, command.operationId(), "ROLLED_BACK", previous);
            }
            if (!state.state().equals("PREPARED")) {
                throw BusinessException.conflict("MEDIA_BINDING_COMMITTED", "动态媒体操作已提交");
            }
            Set<Long> previousSet = Set.copyOf(previous);
            LocalDateTime expiresAt = LocalDateTime.now(clock).plusHours(retentionHours);
            for (Long mediaId : parseJsonIds(state.targetMediaIds())) {
                if (!previousSet.contains(mediaId)) {
                    repository.restoreTemporaryFromPost(mediaId, state.ownerUserId(), postId, expiresAt);
                }
            }
            repository.updatePostBindingState(postId, command.operationId(), "PREPARED", "ROLLED_BACK");
            return postSnapshot(postId, command.operationId(), "ROLLED_BACK", previous);
        });
    }

    /** 查询指定动态媒体操作的权威恢复状态。 */
    public PostMediaBindingSnapshot snapshotPost(PostMediaOperationCommand command) {
        Long postId = parseId(command.postId(), "postId");
        var state = requirePostOperation(repository.lockPostBinding(postId), command.operationId());
        List<Long> ids = state.state().equals("ROLLED_BACK")
                ? parseJsonIds(state.previousMediaIds()) : parseJsonIds(state.targetMediaIds());
        return postSnapshot(postId, command.operationId(), state.state(), ids);
    }

    private void cleanupRemoved(ReviewMediaOperationCommand command) {
        Long reviewId = parseId(command.reviewId(), "reviewId");
        var state = repository.findBinding(reviewId).orElse(null);
        if (state == null || !state.operationId().equals(command.operationId()) || !state.state().equals("COMMITTED")) return;
        Set<Long> target = Set.copyOf(parseJsonIds(state.targetMediaIds()));
        for (Long mediaId : parseJsonIds(state.previousMediaIds())) {
            if (target.contains(mediaId)) continue;
            repository.find(mediaId).filter(asset -> asset.status() == 2)
                    .ifPresent(asset -> deleteObjectQuietly(objectKey(asset.storagePath()), mediaId));
        }
    }

    private void cleanupRemovedPost(PostMediaOperationCommand command) {
        Long postId = parseId(command.postId(), "postId");
        var state = repository.findPostBinding(postId).orElse(null);
        if (state == null || !state.operationId().equals(command.operationId()) || !state.state().equals("COMMITTED")) return;
        Set<Long> target = Set.copyOf(parseJsonIds(state.targetMediaIds()));
        for (Long mediaId : parseJsonIds(state.previousMediaIds())) {
            if (target.contains(mediaId)) continue;
            repository.find(mediaId).filter(asset -> asset.status() == 2)
                    .ifPresent(asset -> deleteObjectQuietly(objectKey(asset.storagePath()), mediaId));
        }
    }

    private void validateTarget(ConsumerMediaAsset asset, Long ownerUserId, Long reviewId, LocalDateTime now) {
        if (asset == null) throw BusinessException.notFound("MEDIA_NOT_FOUND", "媒体资产不存在");
        if (!ownerUserId.equals(asset.ownerUserId())) {
            throw BusinessException.forbidden("MEDIA_NOT_OWNED", "无权使用该媒体资产");
        }
        if (!asset.storagePath().startsWith("/media/user/review/" + ownerUserId + "/")) {
            throw BusinessException.conflict("MEDIA_PURPOSE_MISMATCH", "图片用途与当前业务不一致，请重新上传");
        }
        if (asset.status() == 1 && Integer.valueOf(REVIEW_BOUND_TYPE).equals(asset.boundType())
                && reviewId.equals(asset.boundId())) return;
        if (asset.status() == 1 || asset.boundType() != null || asset.boundId() != null) {
            throw BusinessException.conflict("MEDIA_ALREADY_BOUND", "媒体资产已绑定其他业务");
        }
        if (asset.status() != 0 || asset.expireTime() == null || !asset.expireTime().isAfter(now)) {
            throw BusinessException.conflict("MEDIA_EXPIRED", "临时媒体已过期或删除");
        }
    }

    private void validatePostTarget(ConsumerMediaAsset asset, Long ownerUserId, Long postId, LocalDateTime now) {
        if (asset == null) throw BusinessException.notFound("MEDIA_NOT_FOUND", "媒体资产不存在");
        if (!ownerUserId.equals(asset.ownerUserId())) {
            throw BusinessException.forbidden("MEDIA_NOT_OWNED", "无权使用该媒体资产");
        }
        if (!asset.storagePath().startsWith("/media/user/post/" + ownerUserId + "/")) {
            throw BusinessException.conflict("MEDIA_PURPOSE_MISMATCH", "图片用途与当前业务不一致，请重新上传");
        }
        if (asset.status() == 1 && Integer.valueOf(POST_BOUND_TYPE).equals(asset.boundType())
                && postId.equals(asset.boundId())) return;
        if (asset.status() == 1 || asset.boundType() != null || asset.boundId() != null) {
            throw BusinessException.conflict("MEDIA_ALREADY_BOUND", "媒体资产已绑定其他业务");
        }
        if (asset.status() != 0 || asset.expireTime() == null || !asset.expireTime().isAfter(now)) {
            throw BusinessException.conflict("MEDIA_EXPIRED", "临时媒体已过期或删除");
        }
    }

    private ReviewMediaBindingSnapshot snapshot(Long reviewId, String operationId, String state, List<Long> ids) {
        Map<Long, ConsumerMediaAsset> assets = repository.findAll(ids, false);
        List<ReviewMediaSummary> media = new ArrayList<>();
        for (Long id : ids) {
            ConsumerMediaAsset asset = assets.get(id);
            if (asset == null) throw BusinessException.notFound("MEDIA_NOT_FOUND", "媒体资产不存在");
            media.add(new ReviewMediaSummary(Long.toString(asset.id()), asset.storagePath(), asset.mimeType(),
                    asset.fileSize(), asset.width(), asset.height()));
        }
        return new ReviewMediaBindingSnapshot(Long.toString(reviewId), operationId, state, media);
    }

    private PostMediaBindingSnapshot postSnapshot(Long postId, String operationId, String state, List<Long> ids) {
        Map<Long, ConsumerMediaAsset> assets = repository.findAll(ids, false);
        List<PostMediaSummary> media = new ArrayList<>();
        for (Long id : ids) {
            ConsumerMediaAsset asset = assets.get(id);
            if (asset == null) throw BusinessException.notFound("MEDIA_NOT_FOUND", "媒体资产不存在");
            media.add(new PostMediaSummary(Long.toString(asset.id()), asset.storagePath(), asset.mimeType(),
                    asset.width(), asset.height()));
        }
        return new PostMediaBindingSnapshot(Long.toString(postId), operationId, state, media);
    }

    private ConsumerMediaRepository.BindingState requireOperation(
            java.util.Optional<ConsumerMediaRepository.BindingState> state, String operationId) {
        if (state.isEmpty() || !state.get().operationId().equals(operationId)) {
            throw BusinessException.conflict("MEDIA_BINDING_NOT_FOUND", "点评媒体操作不存在或已被替换");
        }
        return state.get();
    }

    private ConsumerMediaRepository.BindingState requirePostOperation(
            java.util.Optional<ConsumerMediaRepository.BindingState> state, String operationId) {
        if (state.isEmpty() || !state.get().operationId().equals(operationId)) {
            throw BusinessException.conflict("MEDIA_BINDING_NOT_FOUND", "动态媒体操作不存在或已被替换");
        }
        return state.get();
    }

    private <T> ReviewMediaBindingSnapshot execute(String caller, String type, String key, T value,
            java.util.function.Supplier<ReviewMediaBindingSnapshot> action) {
        try {
            String canonical = json.writeValueAsString(value);
            String fingerprint = sha256(canonical);
            var node = commands.execute(caller, type, key, fingerprint,
                    () -> json.valueToTree(action.get()));
            return json.treeToValue(node, ReviewMediaBindingSnapshot.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw BusinessException.conflict("IDEMPOTENCY_KEY_REUSED", "幂等键已用于不同请求");
        }
    }

    private <T> PostMediaBindingSnapshot executePost(String caller, String type, String key, T value,
            java.util.function.Supplier<PostMediaBindingSnapshot> action) {
        try {
            String canonical = json.writeValueAsString(value);
            String fingerprint = sha256(canonical);
            var node = commands.execute(caller, type, key, fingerprint,
                    () -> json.valueToTree(action.get()));
            return json.treeToValue(node, PostMediaBindingSnapshot.class);
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw BusinessException.conflict("IDEMPOTENCY_KEY_REUSED", "幂等键已用于不同请求");
        }
    }

    private List<Long> parseIds(List<String> values) {
        List<Long> ids = values.stream().map(value -> parseId(value, "mediaId")).toList();
        if (ids.size() > 9 || new HashSet<>(ids).size() != ids.size()) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "点评媒体最多9个且不能重复");
        }
        return ids;
    }

    private List<Long> parsePostIds(List<String> values) {
        List<Long> ids = values.stream().map(value -> parseId(value, "mediaId")).toList();
        if (ids.size() > 9 || new HashSet<>(ids).size() != ids.size()) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "动态媒体最多9个且不能重复");
        }
        return ids;
    }

    private List<Long> parseJsonIds(String value) {
        return List.copyOf(json.readValue(value, new TypeReference<List<Long>>() {}));
    }

    private Purpose parsePurpose(String value) {
        try {
            return Purpose.valueOf(value == null ? "" : value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw BusinessException.badRequest("INVALID_IMAGE_PURPOSE",
                    "图片用途仅支持 USER_AVATAR、POST 或 SHOP_REVIEW");
        }
    }

    private Long parseId(String value, String field) {
        try {
            long id = Long.parseLong(value);
            if (id <= 0) throw new NumberFormatException();
            return id;
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ID", field + "必须是正整数字符串");
        }
    }

    private String newStoragePath(Purpose purpose, Long userId, String extension) {
        LocalDate today = LocalDate.now(clock);
        return "/media/user/" + purpose.directory + "/" + userId + "/" + today.getYear() + "/"
                + String.format("%02d", today.getMonthValue()) + "/" + UUID.randomUUID() + "." + extension;
    }

    private String objectKey(String storagePath) {
        if (!storagePath.startsWith("/media/")) throw new IllegalStateException("消费者媒体路径无效");
        return storagePath.substring("/media/".length());
    }

    private ConsumerMediaView view(ConsumerMediaAsset asset) {
        return new ConsumerMediaView(Long.toString(asset.id()), asset.storagePath(), asset.mimeType(),
                asset.fileSize(), asset.width(), asset.height(), asset.expireTime());
    }

    private void deleteObjectQuietly(String objectKey, Long mediaId) {
        if (objectKey.contains("/curated-")) return; // 导入的门店也可能引用该文件
        try {
            storage.delete(objectKey);
            if (mediaId != null) repository.confirmObjectDeleted(mediaId);
        } catch (ObjectStorageException exception) {
            log.warn("[消费者媒体] 对象删除失败，将保留数据库重试标记，mediaId={}", mediaId);
        }
    }

    private BusinessException unavailable(RuntimeException exception) {
        log.warn("[消费者媒体] 对象存储暂不可用，type={}", exception.getClass().getSimpleName());
        return new BusinessException(503, "OBJECT_STORAGE_UNAVAILABLE", "对象存储暂不可用");
    }

    /** 公开媒体字节及权威MIME类型。 */
    public record PublicMediaContent(byte[] content, String mimeType) {
        public PublicMediaContent {
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256不可用", exception);
        }
    }

    private enum Purpose {
        USER_AVATAR("avatar"), POST("post"), SHOP_REVIEW("review");
        private final String directory;
        Purpose(String directory) { this.directory = directory; }
    }
}
