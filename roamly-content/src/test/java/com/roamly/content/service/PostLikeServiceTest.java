package com.roamly.content.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.content.entity.ContentPost;
import com.roamly.content.entity.PostLike;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.ContentPostMapper;
import com.roamly.content.mapper.PostLikeMapper;
import com.roamly.content.service.impl.PostLikeServiceImpl;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.content.security.ContentConsumerAuthority;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class PostLikeServiceTest {
    private final ContentPostMapper posts = mock(ContentPostMapper.class);
    private final PostLikeMapper likes = mock(PostLikeMapper.class);
    private final ContentConsumerAuthority authority = mock(ContentConsumerAuthority.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private PostLikeServiceImpl service;

    @BeforeEach void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(posts.selectById(8L)).thenReturn(visiblePost());
        when(authority.require()).thenReturn(new ConsumerSummary("7", "当前用户", null));
        service = new PostLikeServiceImpl(posts, likes, authority, new TransactionTemplate(transactionManager));
    }

    @Test void likeInsertsOnceAndIncrementsInsideTheLocalTransaction() {
        when(likes.insertIgnore(8L, 7L)).thenReturn(1);
        when(posts.incrementLikedCount(8L)).thenReturn(1);
        service.like(8L);
        InOrder order = inOrder(posts, authority, transactionManager, likes);
        order.verify(posts).selectById(8L);
        order.verify(authority).require();
        order.verify(transactionManager).getTransaction(any());
        order.verify(likes).insertIgnore(8L, 7L);
        order.verify(posts).incrementLikedCount(8L);
    }

    @Test void duplicateLikeAndUnlikeAreIdempotent() {
        when(likes.insertIgnore(8L, 7L)).thenReturn(0);
        service.like(8L);
        verify(posts, never()).incrementLikedCount(8L);

        when(likes.delete(any())).thenReturn(0);
        service.unlike(8L);
        verify(posts, never()).decrementLikedCount(8L);
    }

    @Test void counterConflictFailsTheWholeCommand() {
        when(likes.insertIgnore(8L, 7L)).thenReturn(1);
        when(posts.incrementLikedCount(8L)).thenReturn(0);
        BusinessException error = assertThrows(BusinessException.class, () -> service.like(8L));
        assertEquals(409, error.status());
        assertEquals("POST_STATUS_CONFLICT", error.code());
        verify(transactionManager).rollback(any());
    }

    @Test void hiddenPostUsesStableNotFoundBeforeIdentity() {
        ContentPost hidden = visiblePost();
        hidden.setStatus(1);
        when(posts.selectById(8L)).thenReturn(hidden);
        BusinessException error = assertThrows(BusinessException.class, () -> service.like(8L));
        assertEquals(404, error.status());
        assertEquals("POST_NOT_FOUND", error.code());
        verify(authority, never()).require();
    }

    @Test void listUsesAscendingFactsAndPreservesDeletedUserPlaceholder() {
        PostLike first = like(21L, 11L, LocalDateTime.parse("2026-01-01T10:00:00"));
        PostLike second = like(22L, 12L, LocalDateTime.parse("2026-01-01T10:00:01"));
        when(likes.selectCount(any())).thenReturn(12L);
        when(likes.selectLikePage(8L, 5L, 5)).thenReturn(List.of(first, second));
        when(authority.summary(11L)).thenReturn(new ConsumerSummary("11", "甲", "/a.png"));
        when(authority.summary(12L)).thenThrow(BusinessException.notFound("USER_NOT_FOUND", "用户不存在"));

        var result = service.list(8L, 2, 5);
        assertEquals(List.of("11", "12"), result.items().stream().map(item -> item.id()).toList());
        assertEquals("已注销用户", result.items().get(1).nickName());
        assertEquals(12, result.total());
        verify(authority).optional();
    }

    private ContentPost visiblePost() {
        ContentPost post = new ContentPost();
        post.setId(8L);
        post.setStatus(0);
        post.setLikedCount(0);
        return post;
    }

    private PostLike like(long id, long userId, LocalDateTime time) {
        PostLike like = new PostLike();
        like.setId(id);
        like.setPostId(8L);
        like.setUserId(userId);
        like.setCreateTime(time);
        return like;
    }
}
