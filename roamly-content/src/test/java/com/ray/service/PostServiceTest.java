package com.ray.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ray.entity.ContentPost;
import com.ray.exception.BusinessException;
import com.ray.mapper.ContentPostMapper;
import com.ray.service.impl.PostServiceImpl;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.content.ContentConsumerAuthority;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class PostServiceTest {
    private final ContentPostMapper posts = org.mockito.Mockito.mock(ContentPostMapper.class);
    private final ContentConsumerAuthority authority = org.mockito.Mockito.mock(ContentConsumerAuthority.class);
    private final PlatformTransactionManager transactionManager =
            org.mockito.Mockito.mock(PlatformTransactionManager.class);
    private PostServiceImpl service;

    @BeforeEach
    void setUp() {
        when(authority.require()).thenReturn(new ConsumerSummary("7", "作者", null));
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new PostServiceImpl(posts, authority, new TransactionTemplate(transactionManager));
    }

    @Test
    void authorLogicallyDeletesInsideShortLocalTransaction() {
        when(posts.selectOne(any())).thenReturn(post(7L, 0));
        when(posts.deleteVisiblePost(8L)).thenReturn(1);

        service.delete(8L);

        InOrder order = inOrder(authority, transactionManager, posts);
        order.verify(authority).require();
        order.verify(transactionManager).getTransaction(any());
        order.verify(posts).selectOne(any());
        order.verify(posts).deleteVisiblePost(8L);
        order.verify(transactionManager).commit(any());
    }

    @Test
    void missingOrDeletedPostUsesStableNotFound() {
        when(posts.selectOne(any())).thenReturn(null);
        BusinessException error = assertThrows(BusinessException.class, () -> service.delete(8L));
        assertEquals(404, error.status());
        assertEquals("POST_NOT_FOUND", error.code());
        verify(transactionManager).rollback(any());
    }

    @Test
    void nonAuthorIsForbiddenWithoutUpdating() {
        when(posts.selectOne(any())).thenReturn(post(9L, 0));
        BusinessException error = assertThrows(BusinessException.class, () -> service.delete(8L));
        assertEquals(403, error.status());
        assertEquals("FORBIDDEN", error.code());
        verify(transactionManager).rollback(any());
    }

    @Test
    void conditionalUpdateConflictRollsBack() {
        when(posts.selectOne(any())).thenReturn(post(7L, 0));
        when(posts.deleteVisiblePost(8L)).thenReturn(0);
        BusinessException error = assertThrows(BusinessException.class, () -> service.delete(8L));
        assertEquals(409, error.status());
        assertEquals("POST_STATUS_CONFLICT", error.code());
        verify(transactionManager).rollback(any());
    }

    private ContentPost post(Long userId, int status) {
        ContentPost post = new ContentPost();
        post.setId(8L);
        post.setUserId(userId);
        post.setStatus(status);
        return post;
    }
}
