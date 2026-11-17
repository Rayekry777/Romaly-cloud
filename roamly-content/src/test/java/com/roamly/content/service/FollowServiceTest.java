package com.roamly.content.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.content.entity.Follow;
import com.roamly.content.mapper.FollowMapper;
import com.roamly.content.service.impl.FollowServiceImpl;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.content.security.ContentConsumerAuthority;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class FollowServiceTest {
    private final FollowMapper follows = mock(FollowMapper.class);
    private final ContentConsumerAuthority authority = mock(ContentConsumerAuthority.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private FollowServiceImpl service;

    @BeforeEach void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(authority.require()).thenReturn(new ConsumerSummary("7", "当前用户", null));
        service = new FollowServiceImpl(follows, authority, new TransactionTemplate(transactionManager));
    }

    @Test void existingFollowKeepsTheIdempotentResultAndAuthenticatesBeforeTheTransaction() {
        when(follows.selectCount(any())).thenReturn(1L);
        service.follow(8L);
        verify(follows, never()).insert(any(Follow.class));
        InOrder order = inOrder(authority, transactionManager, follows);
        order.verify(authority).require();
        order.verify(transactionManager).getTransaction(any());
        order.verify(follows).selectCount(any());
    }

    @Test void duplicateInsertFromConcurrentFollowStillSucceeds() {
        when(follows.selectCount(any())).thenReturn(0L);
        when(follows.insert(any(Follow.class))).thenThrow(new DuplicateKeyException("duplicate"));
        service.follow(8L);
        verify(follows).insert(any(Follow.class));
    }

    @Test void statusAndUnfollowReadAndRemoveTheOwnedRelation() {
        when(follows.selectCount(any())).thenReturn(1L, 0L);
        assertTrue(service.isFollowing(8L));
        assertFalse(service.isFollowing(9L));
        service.unfollow(8L);
        verify(follows).delete(any());
    }

    @Test void commonFollowingUsesTheDatabaseIntersectionAndIdentitySummaries() {
        when(follows.selectCommonFollowing(7L, 9L)).thenReturn(List.of(11L, 12L));
        when(authority.summary(11L)).thenReturn(new ConsumerSummary("11", "甲", "/a.png"));
        when(authority.summary(12L)).thenReturn(new ConsumerSummary("12", "乙", null));
        var result = service.listCommonFollowing(9L);
        assertEquals(List.of("11", "12"), result.stream().map(item -> item.id()).toList());
        assertEquals("甲", result.getFirst().nickName());
    }
}
