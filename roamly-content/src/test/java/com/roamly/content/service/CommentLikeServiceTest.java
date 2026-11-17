package com.roamly.content.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.content.entity.PostComment;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.PostCommentLikeMapper;
import com.roamly.content.mapper.PostCommentMapper;
import com.roamly.content.service.impl.CommentLikeServiceImpl;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.content.security.ContentConsumerAuthority;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class CommentLikeServiceTest {
    private final PostCommentMapper comments = mock(PostCommentMapper.class);
    private final PostCommentLikeMapper likes = mock(PostCommentLikeMapper.class);
    private final ContentConsumerAuthority authority = mock(ContentConsumerAuthority.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private CommentLikeServiceImpl service;

    @BeforeEach void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(authority.require()).thenReturn(new ConsumerSummary("7", "当前用户", null));
        when(comments.selectOne(any())).thenReturn(comment(0));
        service = new CommentLikeServiceImpl(
                comments, likes, authority, new TransactionTemplate(transactionManager));
    }

    @Test void authenticatesBeforeTheLockedLocalTransaction() {
        when(likes.insertIgnore(8L, 7L)).thenReturn(1);
        when(comments.incrementLikedCount(8L)).thenReturn(1);
        service.like(8L);
        InOrder order = inOrder(authority, transactionManager, comments, likes);
        order.verify(authority).require();
        order.verify(transactionManager).getTransaction(any());
        order.verify(comments).selectOne(any());
        order.verify(likes).insertIgnore(8L, 7L);
        order.verify(comments).incrementLikedCount(8L);
    }

    @Test void duplicateLikeAndUnlikeDoNotChangeTheCounter() {
        when(likes.insertIgnore(8L, 7L)).thenReturn(0);
        service.like(8L);
        verify(comments, never()).incrementLikedCount(8L);
        when(likes.deleteByCommentAndUser(8L, 7L)).thenReturn(0);
        service.unlike(8L);
        verify(comments, never()).decrementLikedCount(8L);
    }

    @Test void deletedCommentUsesConflictAndHiddenCommentUsesNotFound() {
        when(comments.selectOne(any())).thenReturn(comment(1), comment(2));
        BusinessException deleted = assertThrows(BusinessException.class, () -> service.like(8L));
        assertEquals(409, deleted.status());
        assertEquals("COMMENT_STATUS_CONFLICT", deleted.code());
        BusinessException hidden = assertThrows(BusinessException.class, () -> service.unlike(8L));
        assertEquals(404, hidden.status());
        assertEquals("COMMENT_NOT_FOUND", hidden.code());
    }

    @Test void counterFailureRollsBackTheRelation() {
        when(likes.insertIgnore(8L, 7L)).thenReturn(1);
        when(comments.incrementLikedCount(8L)).thenReturn(0);
        BusinessException error = assertThrows(BusinessException.class, () -> service.like(8L));
        assertEquals(500, error.status());
        assertEquals("COMMENT_COUNTER_FAILED", error.code());
        verify(transactionManager).rollback(any());
    }

    private PostComment comment(int status) {
        PostComment comment = new PostComment();
        comment.setId(8L);
        comment.setPostId(3L);
        comment.setStatus(status);
        comment.setLikedCount(0);
        return comment;
    }
}
