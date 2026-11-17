package com.roamly.merchant.transaction;

import com.roamly.merchant.repository.ReviewMediaChangeStore;
import com.roamly.merchant.event.MerchantDiscoveryEventStore;

import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.entity.ShopReview;
import com.roamly.merchant.entity.ShopReviewMedia;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.merchant.mapper.ShopReviewMapper;
import com.roamly.merchant.mapper.ShopReviewMediaMapper;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在merchant单库短事务内维护点评、媒体ID关系、门店聚合和Outbox。 */
@Service
public class ShopReviewTransaction {
    private final ShopMapper shops;
    private final ShopReviewMapper reviews;
    private final ShopReviewMediaMapper relations;
    private final ReviewMediaChangeStore changes;
    private final MerchantDiscoveryEventStore discoveryEvents;

    public ShopReviewTransaction(ShopMapper shops, ShopReviewMapper reviews,
            ShopReviewMediaMapper relations, ReviewMediaChangeStore changes,
            MerchantDiscoveryEventStore discoveryEvents) {
        this.shops = shops;
        this.reviews = reviews;
        this.relations = relations;
        this.changes = changes;
        this.discoveryEvents = discoveryEvents;
    }

    /** 创建预分配ID的唯一点评并重算门店聚合。 */
    @Transactional
    public ShopReview create(ShopReview review, List<Long> mediaIds, String operationId,
            String eventId, String traceId) {
        requireActiveShop(review.getShopId());
        if (reviews.selectByShopAndUserForUpdate(review.getShopId(), review.getUserId()) != null) {
            throw BusinessException.conflict("REVIEW_ALREADY_EXISTS", "你已经点评过该商户");
        }
        try {
            if (reviews.insertExplicit(review) != 1) throw new IllegalStateException("点评写入失败");
        } catch (DuplicateKeyException exception) {
            throw BusinessException.conflict("REVIEW_ALREADY_EXISTS", "你已经点评过该商户");
        }
        replaceRelations(review.getId(), mediaIds);
        recalculate(review.getShopId());
        changes.append(eventId, "CREATED", review.getId(), review.getShopId(), review.getUserId(),
                operationId, mediaIds, traceId);
        discoveryEvents.appendShopChanged(review.getShopId(), traceId);
        return reviews.selectById(review.getId());
    }

    /** 在行锁下完整替换仍为正常状态的点评。 */
    @Transactional
    public ShopReview update(Long shopId, Long userId, Integer score, String content, List<Long> mediaIds,
            String operationId, String eventId, String traceId) {
        requireActiveShop(shopId);
        ShopReview review = reviews.selectByShopAndUserForUpdate(shopId, userId);
        if (review == null || Integer.valueOf(2).equals(review.getStatus())) {
            throw BusinessException.notFound("REVIEW_NOT_FOUND", "当前用户尚未点评该商户");
        }
        if (!Integer.valueOf(0).equals(review.getStatus())) {
            throw BusinessException.conflict("REVIEW_STATUS_CONFLICT", "点评状态已发生变化");
        }
        if (reviews.updateNormal(review.getId(), shopId, userId, score, content) != 1) {
            throw BusinessException.conflict("REVIEW_STATUS_CONFLICT", "点评状态已发生变化");
        }
        replaceRelations(review.getId(), mediaIds);
        recalculate(shopId);
        changes.append(eventId, "UPDATED", review.getId(), shopId, userId, operationId, mediaIds, traceId);
        discoveryEvents.appendShopChanged(shopId, traceId);
        return reviews.selectById(review.getId());
    }

    /** 幂等删除点评；正常状态以外只有隐藏状态返回冲突。 */
    @Transactional
    public boolean delete(Long shopId, Long userId, String operationId,
            String eventId, String traceId) {
        requireActiveShop(shopId);
        ShopReview review = reviews.selectByShopAndUserForUpdate(shopId, userId);
        if (review == null || Integer.valueOf(2).equals(review.getStatus())) return false;
        if (!Integer.valueOf(0).equals(review.getStatus())) {
            throw BusinessException.conflict("REVIEW_STATUS_CONFLICT", "点评状态不允许删除");
        }
        if (reviews.deleteNormal(review.getId(), shopId, userId) != 1) {
            throw BusinessException.conflict("REVIEW_STATUS_CONFLICT", "点评状态已发生变化");
        }
        relations.deleteByReview(review.getId());
        recalculate(shopId);
        changes.append(eventId, "DELETED", review.getId(), shopId, userId, operationId, List.of(), traceId);
        discoveryEvents.appendShopChanged(shopId, traceId);
        return true;
    }

    private void requireActiveShop(Long shopId) {
        Shop shop = shops.selectByIdForUpdate(shopId);
        if (shop == null || !"ACTIVE".equals(shop.getStatus())) {
            throw BusinessException.notFound("SHOP_NOT_FOUND", "商户不存在或已停用");
        }
    }

    private void replaceRelations(Long reviewId, List<Long> mediaIds) {
        relations.deleteByReview(reviewId);
        for (int i = 0; i < mediaIds.size(); i++) {
            if (relations.insertRelation(new ShopReviewMedia().setReviewId(reviewId)
                    .setMediaAssetId(mediaIds.get(i)).setSort(i)) != 1) {
                throw new IllegalStateException("点评媒体关系写入失败");
            }
        }
    }

    private void recalculate(Long shopId) {
        if (shops.recalculateReviewSummary(shopId) != 1) throw new IllegalStateException("门店点评聚合更新失败");
    }
}
