package com.roamly.merchant.service.impl;

import com.roamly.merchant.client.ReviewEligibilityGateway;
import com.roamly.merchant.client.ReviewMediaGateway;
import com.roamly.merchant.repository.ReviewMediaChangeStore;
import com.roamly.merchant.transaction.ShopReviewTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.merchant.dto.ShopReviewCreateDTO;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.entity.ShopReview;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.ShopMapper;
import com.roamly.merchant.mapper.ShopReviewMapper;
import com.roamly.merchant.mapper.ShopReviewMediaMapper;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.platform.ReviewMediaBindingSnapshot;
import com.roamly.api.platform.ReviewMediaSummary;
import com.roamly.api.trade.ConsumptionEligibility;
import com.roamly.merchant.security.ConsumerReviewAuthority;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 验证点评创建的权限、资格、媒体和本地事务编排顺序。 */
class ShopReviewServiceImplTest {
    private final ShopMapper shops = org.mockito.Mockito.mock(ShopMapper.class);
    private final ShopReviewMapper reviews = org.mockito.Mockito.mock(ShopReviewMapper.class);
    private final ShopReviewMediaMapper relations = org.mockito.Mockito.mock(ShopReviewMediaMapper.class);
    private final ConsumerReviewAuthority authority = org.mockito.Mockito.mock(ConsumerReviewAuthority.class);
    private final ReviewEligibilityGateway eligibility = org.mockito.Mockito.mock(ReviewEligibilityGateway.class);
    private final ReviewMediaGateway media = org.mockito.Mockito.mock(ReviewMediaGateway.class);
    private final ShopReviewTransaction transactions = org.mockito.Mockito.mock(ShopReviewTransaction.class);
    private final ReviewMediaChangeStore changes = org.mockito.Mockito.mock(ReviewMediaChangeStore.class);
    private final IdentifierGenerator identifiers = org.mockito.Mockito.mock(IdentifierGenerator.class);
    private ShopReviewServiceImpl service;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.reset(shops, reviews, relations, authority, eligibility,
                media, transactions, changes, identifiers);
        service = new ShopReviewServiceImpl(shops, reviews, relations, authority, eligibility,
                media, transactions, changes, identifiers);
        when(authority.require()).thenReturn(new ConsumerSummary("8", "旅人", null));
        when(shops.selectById(4L)).thenReturn(new Shop().setId(4L).setStatus("ACTIVE"));
        when(media.traceId()).thenReturn("request-review");
    }

    @Test
    void createFailsClosedWhenNoRedeemedVoucherExists() {
        when(eligibility.query("8", "4")).thenReturn(new ConsumptionEligibility(false, null));
        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.create(4L, new ShopReviewCreateDTO(5, "很好", List.of())));
        assertEquals(403, exception.status());
        assertEquals("REVIEW_REQUIRES_REDEEMED_VOUCHER", exception.code());
        verify(media, never()).prepare(anyString(), any());
    }

    @Test
    void createCommitsLocalFactsBeforeConfirmingMedia() {
        when(eligibility.query("8", "4"))
                .thenReturn(new ConsumptionEligibility(true, "9007199254740993"));
        when(identifiers.nextId(any())).thenReturn(20L);
        var summary = new ReviewMediaSummary("9", "/media/user/review/8/a.png", "image/png", 2, 1, 1);
        when(media.prepare(anyString(), any())).thenAnswer(invocation -> {
            var command = (com.roamly.api.platform.ReviewMediaBindingCommand) invocation.getArgument(1);
            return new ReviewMediaBindingSnapshot("20", command.operationId(), "PREPARED", List.of(summary));
        });
        ShopReview persisted = new ShopReview().setId(20L).setShopId(4L).setUserId(8L)
                .setVerifiedUserVoucherId(9007199254740993L).setScore(5).setContent("很好")
                .setStatus(0).setCreateTime(LocalDateTime.now()).setUpdateTime(LocalDateTime.now());
        when(transactions.create(any(), eq(List.of(9L)), anyString(), anyString(), eq("request-review")))
                .thenReturn(persisted);
        when(media.commit(anyString(), any())).thenAnswer(invocation -> {
            var command = (com.roamly.api.platform.ReviewMediaOperationCommand) invocation.getArgument(1);
            return new ReviewMediaBindingSnapshot("20", command.operationId(), "COMMITTED", List.of(summary));
        });

        var result = service.create(4L, new ShopReviewCreateDTO(5, " 很好 ", List.of("9")));

        assertEquals("20", result.id());
        assertEquals("9007199254740993", persisted.getVerifiedUserVoucherId().toString());
        assertEquals("9", result.media().getFirst().id());
        verify(changes).confirm(anyString(), anyString());
    }

    @Test
    void duplicateMediaIsRejectedBeforePlatformCall() {
        when(eligibility.query("8", "4"))
                .thenReturn(new ConsumptionEligibility(true, "10"));
        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.create(4L, new ShopReviewCreateDTO(5, "很好", List.of("9", "9"))));
        assertEquals("INVALID_ARGUMENT", exception.code());
        verify(media, never()).prepare(anyString(), any());
    }

    @Test
    void matchingCreateRetryCompletesPreparedPlatformChangeWithOriginalEvent() {
        var persisted = new ShopReview().setId(20L).setShopId(4L).setUserId(8L)
                .setVerifiedUserVoucherId(10L).setScore(5).setContent("很好").setStatus(0)
                .setCreateTime(LocalDateTime.now()).setUpdateTime(LocalDateTime.now());
        when(reviews.selectByShopAndUser(4L, 8L)).thenReturn(persisted);
        when(relations.selectByReview(20L)).thenReturn(List.of());
        when(changes.findUnconfirmed(20L, "CREATED"))
                .thenReturn(new ReviewMediaChangeStore.PendingChange("event-original",
                        "review:20:e3b0c44298fc1c149afbf4c8996fb924", List.of()));
        when(media.snapshot(any())).thenReturn(new ReviewMediaBindingSnapshot("20",
                "review:20:e3b0c44298fc1c149afbf4c8996fb924", "PREPARED", List.of()));
        when(media.commit(eq("review-commit-event-original"), any())).thenReturn(
                new ReviewMediaBindingSnapshot("20", "review:20:e3b0c44298fc1c149afbf4c8996fb924",
                        "COMMITTED", List.of()));

        var result = service.create(4L, new ShopReviewCreateDTO(5, "很好", List.of()));

        assertEquals("20", result.id());
        verify(changes).confirm("event-original", "review:20:e3b0c44298fc1c149afbf4c8996fb924");
        verify(eligibility, never()).query(anyString(), anyString());
        verify(transactions, never()).create(any(), any(), anyString(), anyString(), anyString());
    }

    @Test
    void successfulCreateReplayStillReturnsLifetimeUniqueConflict() {
        var persisted = new ShopReview().setId(20L).setShopId(4L).setUserId(8L)
                .setVerifiedUserVoucherId(10L).setScore(5).setContent("很好").setStatus(0);
        when(reviews.selectByShopAndUser(4L, 8L)).thenReturn(persisted);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.create(4L, new ShopReviewCreateDTO(5, "很好", List.of())));

        assertEquals("REVIEW_ALREADY_EXISTS", exception.code());
        verify(media, never()).snapshot(any());
    }
}
