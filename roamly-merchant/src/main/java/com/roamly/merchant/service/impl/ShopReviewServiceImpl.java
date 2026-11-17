package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ReviewEligibilityGateway;
import com.roamly.merchant.client.ReviewMediaGateway;
import com.roamly.merchant.repository.ReviewMediaChangeStore;
import com.roamly.merchant.transaction.ShopReviewTransaction;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.merchant.dto.ShopReviewCreateDTO;
import com.roamly.merchant.dto.ShopReviewUpdateDTO;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.entity.ShopReview;
import com.roamly.merchant.entity.ShopReviewMedia;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.merchant.mapper.ShopReviewMapper;
import com.roamly.merchant.mapper.ShopReviewMediaMapper;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.service.ShopReviewService;
import com.roamly.merchant.utils.converter.IdUtils;
import com.roamly.merchant.vo.ReviewMediaVO;
import com.roamly.merchant.vo.ShopReviewVO;
import com.roamly.merchant.vo.UserVO;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.platform.ReviewMediaBindingCommand;
import com.roamly.api.platform.ReviewMediaBindingSnapshot;
import com.roamly.api.platform.ReviewMediaOperationCommand;
import com.roamly.api.platform.ReviewMediaSummary;
import com.roamly.merchant.security.ConsumerReviewAuthority;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 编排identity、trade、platform，并仅在merchant本地短事务修改点评事实。 */
@Slf4j
@Service
public class ShopReviewServiceImpl implements ShopReviewService {
    private static final int NORMAL = 0;
    private static final int DELETED = 2;
    private final ShopMapper shops;
    private final ShopReviewMapper reviews;
    private final ShopReviewMediaMapper relations;
    private final ConsumerReviewAuthority authority;
    private final ReviewEligibilityGateway eligibility;
    private final ReviewMediaGateway media;
    private final ShopReviewTransaction transactions;
    private final ReviewMediaChangeStore changes;
    private final IdentifierGenerator identifiers;

    public ShopReviewServiceImpl(ShopMapper shops, ShopReviewMapper reviews, ShopReviewMediaMapper relations,
            ConsumerReviewAuthority authority, ReviewEligibilityGateway eligibility, ReviewMediaGateway media,
            ShopReviewTransaction transactions, ReviewMediaChangeStore changes, IdentifierGenerator identifiers) {
        this.shops = shops;
        this.reviews = reviews;
        this.relations = relations;
        this.authority = authority;
        this.eligibility = eligibility;
        this.media = media;
        this.transactions = transactions;
        this.changes = changes;
        this.identifiers = identifiers;
    }

    /** 按单体排序和分页规则查询公开点评；可选Bearer只影响editable。 */
    @Override
    public PageResult<ShopReviewVO> list(Long shopId, int page, int size, String sort) {
        requireActiveShop(shopId);
        if (page < 1 || size < 1 || size > 100) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "page必须大于等于1，size必须在1到100之间");
        }
        String normalizedSort = parseSort(sort);
        ConsumerSummary current = authority.optional();
        long total = reviews.countNormal(shopId);
        List<ShopReview> rows = reviews.selectNormalPage(shopId, normalizedSort, (long) (page - 1) * size, size);
        return new PageResult<>(toViews(rows, current), page, size, total);
    }

    /** 权威校验核销资格后创建唯一点评，并在本地提交后确认platform媒体。 */
    @Override
    public ShopReviewVO create(Long shopId, ShopReviewCreateDTO request) {
        ConsumerSummary consumer = authority.require();
        Long userId = IdUtils.parse(consumer.id(), "userId");
        requireActiveShop(shopId);
        List<Long> mediaIds = parseMediaIds(request.mediaIds());
        ShopReview existing = reviews.selectByShopAndUser(shopId, userId);
        if (existing != null) {
            ReviewMediaBindingSnapshot recovered = recoverMatching(existing, request.score(), request.content(),
                    mediaIds, "CREATED");
            if (recovered != null) return toView(existing, consumer, recovered.media(), userId);
            throw BusinessException.conflict("REVIEW_ALREADY_EXISTS", "你已经点评过该商户");
        }
        var qualified = eligibility.query(userId.toString(), shopId.toString());
        if (!qualified.eligible()) {
            throw BusinessException.forbidden("REVIEW_REQUIRES_REDEEMED_VOUCHER", "完成该门店消费核销后才能点评");
        }
        Long voucherId = IdUtils.parse(qualified.latestRedeemedVoucherId(), "verifiedUserVoucherId");
        Long reviewId = identifiers.nextId(new ShopReview()).longValue();
        String operationId = operationId(reviewId, mediaIds);
        String eventId = UUID.randomUUID().toString();
        ReviewMediaBindingSnapshot prepared = prepare(reviewId, userId, mediaIds, operationId, eventId);
        ShopReview saved;
        try {
            saved = transactions.create(new ShopReview().setId(reviewId).setShopId(shopId).setUserId(userId)
                            .setVerifiedUserVoucherId(voucherId).setScore(request.score())
                            .setContent(request.content()).setStatus(NORMAL),
                    mediaIds, operationId, eventId, media.traceId());
        } catch (RuntimeException exception) {
            restoreAfterFailure(reviewId, userId, operationId, prepared.state(), List.of(), eventId);
            throw exception;
        }
        ReviewMediaBindingSnapshot committed = commit(reviewId, mediaIds, operationId, eventId);
        changes.confirm(eventId, operationId);
        log.info("[商户点评] 点评创建成功，reviewId={}，shopId={}，userId={}", reviewId, shopId, userId);
        return toView(saved, consumer, committed.media(), userId);
    }

    /** 完整替换评分、正文和媒体顺序；历史核销券快照保持不变。 */
    @Override
    public ShopReviewVO update(Long shopId, ShopReviewUpdateDTO request) {
        ConsumerSummary consumer = authority.require();
        Long userId = IdUtils.parse(consumer.id(), "userId");
        requireActiveShop(shopId);
        ShopReview current = requireNormalReview(shopId, userId);
        List<Long> previous = relationIds(current.getId());
        List<Long> target = parseMediaIds(request.mediaIds());
        ReviewMediaBindingSnapshot recovered = recoverMatching(current, request.score(), request.content(),
                target, "UPDATED");
        if (recovered != null) return toView(current, consumer, recovered.media(), userId);
        String operationId = operationId(current.getId(), target);
        String eventId = UUID.randomUUID().toString();
        ReviewMediaBindingSnapshot prepared = prepare(current.getId(), userId, target, operationId, eventId);
        ShopReview saved;
        try {
            saved = transactions.update(shopId, userId, request.score(), request.content(), target,
                    operationId, eventId, media.traceId());
        } catch (RuntimeException exception) {
            restoreAfterFailure(current.getId(), userId, operationId, prepared.state(), previous, eventId);
            throw exception;
        }
        ReviewMediaBindingSnapshot committed = commit(current.getId(), target, operationId, eventId);
        changes.confirm(eventId, operationId);
        log.info("[商户点评] 点评更新成功，reviewId={}，shopId={}，userId={}", current.getId(), shopId, userId);
        return toView(saved, consumer, committed.media(), userId);
    }

    /** 删除不存在或已删除点评时保持204；正常点评显式清空正文和媒体关系。 */
    @Override
    public void delete(Long shopId) {
        ConsumerSummary consumer = authority.require();
        Long userId = IdUtils.parse(consumer.id(), "userId");
        requireActiveShop(shopId);
        ShopReview current = reviews.selectByShopAndUser(shopId, userId);
        if (current == null) return;
        if (Integer.valueOf(DELETED).equals(current.getStatus())) {
            recoverMatching(current, current.getScore(), current.getContent(), List.of(), "DELETED");
            return;
        }
        if (!Integer.valueOf(NORMAL).equals(current.getStatus())) {
            throw BusinessException.conflict("REVIEW_STATUS_CONFLICT", "点评状态不允许删除");
        }
        List<Long> previous = relationIds(current.getId());
        String operationId = operationId(current.getId(), List.of());
        String eventId = UUID.randomUUID().toString();
        ReviewMediaBindingSnapshot prepared = prepare(current.getId(), userId, List.of(), operationId, eventId);
        try {
            if (!transactions.delete(shopId, userId, operationId, eventId, media.traceId())) return;
        } catch (RuntimeException exception) {
            restoreAfterFailure(current.getId(), userId, operationId, prepared.state(), previous, eventId);
            throw exception;
        }
        commit(current.getId(), List.of(), operationId, eventId);
        changes.confirm(eventId, operationId);
        log.info("[商户点评] 点评删除成功，reviewId={}，shopId={}，userId={}", current.getId(), shopId, userId);
    }

    private List<ShopReviewVO> toViews(List<ShopReview> rows, ConsumerSummary current) {
        if (rows == null || rows.isEmpty()) return List.of();
        Map<Long, ConsumerSummary> authors = new HashMap<>();
        for (ShopReview row : rows) {
            authors.computeIfAbsent(row.getUserId(), id -> authority.summary(id.toString()));
        }
        Map<Long, List<Long>> idsByReview = new LinkedHashMap<>();
        rows.forEach(row -> idsByReview.put(row.getId(), new ArrayList<>()));
        List<ShopReviewMedia> loaded = relations.selectByReviews(rows.stream().map(ShopReview::getId).toList());
        if (loaded != null) loaded.forEach(relation -> idsByReview.get(relation.getReviewId())
                .add(relation.getMediaAssetId()));
        Long currentUserId = current == null ? null : IdUtils.parse(current.id(), "userId");
        List<ShopReviewVO> result = new ArrayList<>();
        for (ShopReview row : rows) {
            List<Long> ids = idsByReview.get(row.getId());
            List<ReviewMediaSummary> summaries = ids.isEmpty() ? List.of()
                    : requireSnapshot(media.snapshot(new ReviewMediaOperationCommand(
                            row.getId().toString(), operationId(row.getId(), ids))), row.getId(), ids).media();
            result.add(toView(row, authors.get(row.getUserId()), summaries, currentUserId));
        }
        return List.copyOf(result);
    }

    private ShopReviewVO toView(ShopReview review, ConsumerSummary author,
            List<ReviewMediaSummary> summaries, Long currentUserId) {
        UserVO user = author == null ? null : new UserVO(author.id(), author.nickName(), author.icon());
        List<ReviewMediaVO> mediaViews = summaries.stream().map(value -> new ReviewMediaVO(
                value.id(), value.url(), value.mimeType(), value.size(), value.width(), value.height())).toList();
        return new ShopReviewVO(review.getId().toString(), review.getShopId().toString(), user,
                review.getScore() == null ? 0 : review.getScore(), review.getContent(), mediaViews,
                review.getVerifiedUserVoucherId() != null,
                currentUserId != null && currentUserId.equals(review.getUserId()),
                status(review.getStatus()), review.getCreateTime(), review.getUpdateTime());
    }

    private ReviewMediaBindingSnapshot prepare(Long reviewId, Long userId, List<Long> target,
            String operationId, String eventId) {
        var command = new ReviewMediaBindingCommand(reviewId.toString(), userId.toString(),
                target.stream().map(value -> value.toString()).toList(), operationId);
        return requireSnapshot(media.prepare("review-prepare-" + eventId, command), reviewId, target);
    }

    private ReviewMediaBindingSnapshot commit(Long reviewId, List<Long> target,
            String operationId, String eventId) {
        var result = requireSnapshot(media.commit("review-commit-" + eventId,
                new ReviewMediaOperationCommand(reviewId.toString(), operationId)), reviewId, target);
        if (!"COMMITTED".equals(result.state())) {
            throw new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "点评媒体服务暂不可用");
        }
        return result;
    }

    private void restoreAfterFailure(Long reviewId, Long userId, String failedOperationId,
            String preparedState, List<Long> previous, String eventId) {
        if (!"PREPARED".equals(preparedState)) return;
        try {
            media.rollback("review-rollback-" + eventId,
                    new ReviewMediaOperationCommand(reviewId.toString(), failedOperationId));
            String previousOperation = operationId(reviewId, previous);
            String restoreId = UUID.randomUUID().toString();
            var restore = new ReviewMediaBindingCommand(reviewId.toString(), userId.toString(),
                    previous.stream().map(value -> value.toString()).toList(), previousOperation);
            media.prepare("review-restore-prepare-" + restoreId, restore);
            media.commit("review-restore-commit-" + restoreId,
                    new ReviewMediaOperationCommand(reviewId.toString(), previousOperation));
        } catch (RuntimeException recoveryFailure) {
            log.warn("[商户点评] 本地事务失败后的媒体恢复未完成，reviewId={}，type={}",
                    reviewId, recoveryFailure.getClass().getSimpleName());
        }
    }

    private ReviewMediaBindingSnapshot requireSnapshot(
            ReviewMediaBindingSnapshot snapshot, Long reviewId, List<Long> expectedIds) {
        if (snapshot == null || !reviewId.toString().equals(snapshot.reviewId())
                || snapshot.operationId() == null || snapshot.state() == null) {
            throw new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "点评媒体服务暂不可用");
        }
        List<String> actual = snapshot.media().stream().map(ReviewMediaSummary::id).toList();
        if (!actual.equals(expectedIds.stream().map(value -> value.toString()).toList())) {
            throw new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "点评媒体服务暂不可用");
        }
        return snapshot;
    }

    private ReviewMediaBindingSnapshot recoverMatching(ShopReview review, Integer score, String content,
            List<Long> expectedIds, String action) {
        var pending = changes.findUnconfirmed(review.getId(), action);
        if (pending == null || !Objects.equals(review.getScore(), score)
                || !Objects.equals(review.getContent(), content)
                || !relationIds(review.getId()).equals(expectedIds)
                || !pending.mediaIds().equals(expectedIds)
                || !pending.operationId().equals(operationId(review.getId(), expectedIds))) return null;
        var command = new ReviewMediaOperationCommand(review.getId().toString(), pending.operationId());
        ReviewMediaBindingSnapshot current = requireSnapshot(
                media.snapshot(command), review.getId(), expectedIds);
        ReviewMediaBindingSnapshot committed = switch (current.state()) {
            case "PREPARED" -> commit(review.getId(), expectedIds, pending.operationId(), pending.eventId());
            case "COMMITTED" -> current;
            default -> throw new BusinessException(503, "PLATFORM_MEDIA_RECOVERY_REQUIRED",
                    "点评媒体状态需要恢复");
        };
        changes.confirm(pending.eventId(), pending.operationId());
        return committed;
    }

    private ShopReview requireNormalReview(Long shopId, Long userId) {
        ShopReview review = reviews.selectByShopAndUser(shopId, userId);
        if (review == null || Integer.valueOf(DELETED).equals(review.getStatus())) {
            throw BusinessException.notFound("REVIEW_NOT_FOUND", "当前用户尚未点评该商户");
        }
        if (!Integer.valueOf(NORMAL).equals(review.getStatus())) {
            throw BusinessException.conflict("REVIEW_STATUS_CONFLICT", "点评状态已发生变化");
        }
        return review;
    }

    private Shop requireActiveShop(Long shopId) {
        Shop shop = shops.selectById(shopId);
        if (shop == null || !"ACTIVE".equals(shop.getStatus())) {
            throw BusinessException.notFound("SHOP_NOT_FOUND", "商户不存在或已停用");
        }
        return shop;
    }

    private List<Long> relationIds(Long reviewId) {
        List<ShopReviewMedia> rows = relations.selectByReview(reviewId);
        return rows == null ? List.of() : rows.stream().map(ShopReviewMedia::getMediaAssetId).toList();
    }

    private List<Long> parseMediaIds(List<String> values) {
        List<Long> ids = values.stream().map(value -> IdUtils.parse(value, "mediaIds")).toList();
        if (ids.size() > 9 || new HashSet<>(ids).size() != ids.size()) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "mediaIds最多9个且不能重复");
        }
        return ids;
    }

    private String parseSort(String value) {
        if (value == null || value.isBlank()) return "LATEST";
        String normalized = value.toUpperCase(Locale.ROOT);
        if (!normalized.equals("LATEST") && !normalized.equals("HIGHEST_SCORE")) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "sort仅支持LATEST或HIGHEST_SCORE");
        }
        return normalized;
    }

    private String operationId(Long reviewId, List<Long> mediaIds) {
        String ids = mediaIds.stream().map(value -> value.toString())
                .reduce((left, right) -> left + "," + right).orElse("");
        return "review:" + reviewId + ":" + sha256(ids).substring(0, 32);
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256不可用", exception);
        }
    }

    private String status(Integer value) {
        if (Objects.equals(value, 1)) return "HIDDEN";
        if (Objects.equals(value, 2)) return "DELETED";
        return "NORMAL";
    }
}
