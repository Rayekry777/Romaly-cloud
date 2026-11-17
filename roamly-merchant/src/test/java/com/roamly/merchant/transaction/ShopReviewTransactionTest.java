package com.roamly.merchant.transaction;

import com.roamly.merchant.repository.ReviewMediaChangeStore;
import com.roamly.merchant.event.MerchantDiscoveryEventStore;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.entity.ShopReview;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.merchant.mapper.ShopReviewMapper;
import com.roamly.merchant.mapper.ShopReviewMediaMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 验证点评事实、媒体关系、门店聚合与恢复事实共享本地事务边界。 */
class ShopReviewTransactionTest {
    private ShopMapper shops;
    private ShopReviewMapper reviews;
    private ShopReviewMediaMapper relations;
    private ReviewMediaChangeStore changes;
    private MerchantDiscoveryEventStore discoveryEvents;
    private ShopReviewTransaction transaction;

    @BeforeEach
    void setUp() {
        shops = mock(ShopMapper.class);
        reviews = mock(ShopReviewMapper.class);
        relations = mock(ShopReviewMediaMapper.class);
        changes = mock(ReviewMediaChangeStore.class);
        discoveryEvents = mock(MerchantDiscoveryEventStore.class);
        transaction = new ShopReviewTransaction(shops, reviews, relations, changes, discoveryEvents);
        when(shops.selectByIdForUpdate(4L)).thenReturn(new Shop().setId(4L).setStatus("ACTIVE"));
    }

    @Test
    void createRecalculatesAndAppendsCompleteShopDiscoveryFact() {
        var review = new ShopReview().setId(21L).setShopId(4L).setUserId(8L)
                .setScore(5).setContent("很好").setStatus(0);
        when(reviews.insertExplicit(review)).thenReturn(1);
        when(relations.insertRelation(org.mockito.ArgumentMatchers.any())).thenReturn(1);
        when(shops.recalculateReviewSummary(4L)).thenReturn(1);
        when(reviews.selectById(21L)).thenReturn(review);

        transaction.create(review, List.of(9L), "operation", "event", "trace");

        verify(shops).recalculateReviewSummary(4L);
        verify(discoveryEvents).appendShopChanged(4L, "trace");
    }

    @Test
    void updateRecalculatesAndAppendsCompleteShopDiscoveryFact() {
        var review = new ShopReview().setId(20L).setShopId(4L).setUserId(8L)
                .setScore(4).setContent("原内容").setStatus(0);
        when(reviews.selectByShopAndUserForUpdate(4L, 8L)).thenReturn(review);
        when(reviews.updateNormal(20L, 4L, 8L, 5, "新内容")).thenReturn(1);
        when(shops.recalculateReviewSummary(4L)).thenReturn(1);
        when(reviews.selectById(20L)).thenReturn(review);

        transaction.update(4L, 8L, 5, "新内容", List.of(), "operation", "event", "trace");

        verify(shops).recalculateReviewSummary(4L);
        verify(discoveryEvents).appendShopChanged(4L, "trace");
    }

    @Test
    void deletedReviewRemainsIdempotentWithoutAggregateOrOutboxWrites() {
        when(reviews.selectByShopAndUserForUpdate(4L, 8L))
                .thenReturn(new ShopReview().setId(20L).setShopId(4L).setUserId(8L).setStatus(2));

        assertFalse(transaction.delete(4L, 8L, "operation", "event", "trace"));

        verify(reviews, never()).deleteNormal(20L, 4L, 8L);
        verifyNoInteractions(relations, changes, discoveryEvents);
        verify(shops, never()).recalculateReviewSummary(4L);
    }

    @Test
    void normalDeleteClearsFactRelationsAndRecalculatesBeforeAppendingRecoveryFact() {
        when(reviews.selectByShopAndUserForUpdate(4L, 8L))
                .thenReturn(new ShopReview().setId(20L).setShopId(4L).setUserId(8L).setStatus(0));
        when(reviews.deleteNormal(20L, 4L, 8L)).thenReturn(1);
        when(shops.recalculateReviewSummary(4L)).thenReturn(1);

        assertTrue(transaction.delete(4L, 8L, "operation", "event", "trace"));

        verify(reviews).deleteNormal(20L, 4L, 8L);
        verify(relations).deleteByReview(20L);
        verify(shops).recalculateReviewSummary(4L);
        verify(changes).append("event", "DELETED", 20L, 4L, 8L,
                "operation", List.of(), "trace");
        verify(discoveryEvents).appendShopChanged(4L, "trace");
    }

    @Test
    void lifetimeUniqueReviewConflictStopsBeforeMediaAndOutboxWrites() {
        when(reviews.selectByShopAndUserForUpdate(4L, 8L))
                .thenReturn(new ShopReview().setId(20L).setShopId(4L).setUserId(8L).setStatus(2));
        var candidate = new ShopReview().setId(21L).setShopId(4L).setUserId(8L).setStatus(0);

        assertThrows(BusinessException.class,
                () -> transaction.create(candidate, List.of(9L), "operation", "event", "trace"));

        verify(reviews, never()).insertExplicit(candidate);
        verify(relations, never()).insertRelation(org.mockito.ArgumentMatchers.any());
        verify(changes, never()).append(anyString(), anyString(), eq(21L), eq(4L), eq(8L),
                anyString(), eq(List.of(9L)), anyString());
    }
}
