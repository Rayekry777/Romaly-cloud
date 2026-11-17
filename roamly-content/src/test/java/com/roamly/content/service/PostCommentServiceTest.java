package com.roamly.content.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.content.entity.ContentPost;
import com.roamly.content.entity.PostComment;
import com.roamly.content.entity.PostCommentLike;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.ContentPostMapper;
import com.roamly.content.mapper.PostCommentLikeMapper;
import com.roamly.content.mapper.PostCommentMapper;
import com.roamly.content.service.impl.PostCommentServiceImpl;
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

class PostCommentServiceTest {
    private final ContentPostMapper posts = mock(ContentPostMapper.class);
    private final PostCommentMapper comments = mock(PostCommentMapper.class);
    private final PostCommentLikeMapper likes = mock(PostCommentLikeMapper.class);
    private final ContentConsumerAuthority authority = mock(ContentConsumerAuthority.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private PostCommentServiceImpl service;

    @BeforeEach void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(authority.require()).thenReturn(new ConsumerSummary("7", "当前用户", null));
        when(authority.optional()).thenReturn(new ConsumerSummary("7", "当前用户", null));
        when(authority.summary(7L)).thenReturn(new ConsumerSummary("7", "当前用户", "/7.png"));
        when(authority.summary(8L)).thenReturn(new ConsumerSummary("8", "动态作者", "/8.png"));
        when(posts.selectOne(any())).thenReturn(post());
        when(likes.selectList(any())).thenReturn(List.of());
        service = new PostCommentServiceImpl(
                posts, comments, likes, authority, new TransactionTemplate(transactionManager));
    }

    @Test void createsRootInsideLocalTransactionAndResolvesIdentityAfterCommit() {
        when(comments.insert(any(PostComment.class))).thenAnswer(invocation -> {
            PostComment value = invocation.getArgument(0);
            value.setId(101L);
            return 1;
        });
        when(posts.incrementCommentCount(9L)).thenReturn(1);

        var result = service.createRoot(9L, "  环境很好  ");

        assertEquals("101", result.id());
        assertEquals("环境很好", result.content());
        assertTrue(result.deletable());
        InOrder order = inOrder(authority, transactionManager, comments, posts);
        order.verify(authority).require();
        order.verify(transactionManager).getTransaction(any());
        order.verify(comments).insert(any(PostComment.class));
        order.verify(posts).incrementCommentCount(9L);
        order.verify(transactionManager).commit(any());
        order.verify(authority).summary(7L);
    }

    @Test void rootCounterFailureRollsBackTheInsertedComment() {
        when(comments.insert(any(PostComment.class))).thenReturn(1);
        when(posts.incrementCommentCount(9L)).thenReturn(0);
        BusinessException failure = assertThrows(BusinessException.class,
                () -> service.createRoot(9L, "评论"));
        assertEquals(500, failure.status());
        assertEquals("COMMENT_CREATE_FAILED", failure.code());
        verify(transactionManager).rollback(any());
        verify(authority, never()).summary(any());
    }

    @Test void createsNestedReplyAndIncludesTheDirectTargetSummary() {
        PostComment target = comment(102L, 9L, 8L, 101L, 0);
        PostComment root = comment(101L, 9L, 8L, null, 0);
        when(comments.selectOne(any())).thenReturn(target, root);
        when(comments.insert(any(PostComment.class))).thenAnswer(invocation -> {
            PostComment value = invocation.getArgument(0);
            value.setId(103L);
            return 1;
        });
        when(comments.incrementReplyCount(101L)).thenReturn(1);
        when(posts.incrementCommentCount(9L)).thenReturn(1);

        var result = service.createReply(102L, "  收到  ");

        assertEquals("103", result.id());
        assertEquals("101", result.rootId());
        assertEquals("8", result.replyToUser().id());
        assertEquals("收到", result.content());
        verify(comments).incrementReplyCount(101L);
        verify(posts).incrementCommentCount(9L);
    }

    @Test void postAuthorReplyMarksTheRoot() {
        when(authority.require()).thenReturn(new ConsumerSummary("8", "动态作者", null));
        PostComment root = comment(101L, 9L, 7L, null, 0);
        when(comments.selectOne(any())).thenReturn(root, root);
        when(comments.insert(any(PostComment.class))).thenAnswer(invocation -> {
            invocation.<PostComment>getArgument(0).setId(102L);
            return 1;
        });
        when(comments.incrementReplyCount(101L)).thenReturn(1);
        when(posts.incrementCommentCount(9L)).thenReturn(1);

        service.createReply(101L, "作者回复");
        verify(comments).markAuthorReplied(101L);
    }

    @Test void deletionIsAuthorOnlyAndRepeatedDeletionIsIdempotent() {
        when(comments.selectOne(any())).thenReturn(comment(101L, 9L, 8L, null, 0));
        BusinessException forbidden = assertThrows(BusinessException.class, () -> service.delete(101L));
        assertEquals(403, forbidden.status());
        assertEquals("FORBIDDEN", forbidden.code());
        verify(comments, never()).markDeleted(101L);

        when(comments.selectOne(any())).thenReturn(comment(102L, 9L, 7L, null, 1));
        service.delete(102L);
        verify(comments, never()).markDeleted(102L);
    }

    @Test void deletingReplyUpdatesBothCountersAndAuthorParticipation() {
        when(comments.selectOne(any())).thenReturn(comment(102L, 9L, 7L, 101L, 0));
        when(comments.markDeleted(102L)).thenReturn(1);
        when(posts.decrementCommentCount(9L)).thenReturn(1);
        when(comments.decrementReplyCount(101L)).thenReturn(1);
        when(comments.countPostAuthorReplies(101L)).thenReturn(0);
        when(comments.setAuthorReplied(101L, 0)).thenReturn(1);

        service.delete(102L);

        verify(posts).decrementCommentCount(9L);
        verify(comments).decrementReplyCount(101L);
        verify(comments).countPostAuthorReplies(101L);
        verify(comments).setAuthorReplied(101L, 0);
    }

    @Test void listsDeletedRootPlaceholderWithTwoReplyPreviewAndLikedState() {
        PostComment root = comment(101L, 9L, 8L, null, 1);
        root.setReplyCount(3);
        PostComment first = comment(102L, 9L, 7L, 101L, 0);
        first.setParentId(101L);
        first.setReplyToUserId(8L);
        PostComment second = comment(103L, 9L, 8L, 101L, 0);
        PostComment third = comment(104L, 9L, 7L, 101L, 0);
        first.setCreateTime(LocalDateTime.parse("2026-10-19T10:00:01"));
        second.setCreateTime(LocalDateTime.parse("2026-10-19T10:00:02"));
        third.setCreateTime(LocalDateTime.parse("2026-10-19T10:00:03"));
        PostCommentLike liked = new PostCommentLike();
        liked.setCommentId(102L);
        when(comments.selectRoots(9L, "HOT", null, null, 0, 11)).thenReturn(List.of(root));
        when(comments.selectRepliesByRoots(List.of(101L))).thenReturn(List.of(first, second, third));
        when(likes.selectList(any())).thenReturn(List.of(liked));

        var page = service.listThreads(9L, "unexpected", null, 0, 10);

        assertEquals(1, page.items().size());
        assertNull(page.items().getFirst().root().content());
        assertTrue(page.items().getFirst().root().deleted());
        assertEquals(0, page.items().getFirst().root().likedCount());
        assertEquals(2, page.items().getFirst().previewReplies().size());
        assertTrue(page.items().getFirst().previewReplies().getFirst().likedByMe());
        assertTrue(page.items().getFirst().hasMoreReplies());
        assertFalse(page.hasMore());
    }

    @Test void rejectsOffsetWithoutCursorBeforeCommentQuery() {
        BusinessException failure = assertThrows(BusinessException.class,
                () -> service.listThreads(9L, "HOT", null, 1, 10));
        assertEquals("INVALID_ARGUMENT", failure.code());
        verify(comments, never()).selectRoots(any(), any(), any(), any(), anyInt(), anyInt());
    }

    @Test void selectsOneQualifiedHighlightPerPostAndTruncatesByCodePoint() {
        PostComment selected = comment(201L, 9L, 7L, null, 0);
        selected.setContent("评".repeat(121));
        selected.setLikedCount(3);
        selected.setReplyCount(2);
        PostComment lower = comment(202L, 9L, 8L, null, 0);
        lower.setLikedCount(3);
        when(comments.selectList(any())).thenReturn(List.of(selected, lower));

        var result = service.findHighlights(List.of(9L));

        assertEquals(1, result.size());
        assertEquals("201", result.get(9L).id());
        assertEquals(121, result.get(9L).contentPreview().length());
        assertTrue(result.get(9L).contentPreview().endsWith("…"));
        assertEquals("当前用户", result.get(9L).author().nickName());
    }

    private ContentPost post() {
        ContentPost value = new ContentPost();
        value.setId(9L);
        value.setUserId(8L);
        value.setStatus(0);
        value.setCommentCount(0);
        return value;
    }

    private PostComment comment(long id, long postId, long userId, Long rootId, int status) {
        PostComment value = new PostComment();
        value.setId(id);
        value.setPostId(postId);
        value.setUserId(userId);
        value.setRootId(rootId);
        value.setContent("内容");
        value.setLikedCount(0);
        value.setReplyCount(0);
        value.setAuthorReplied(0);
        value.setStatus(status);
        value.setCreateTime(LocalDateTime.parse("2026-10-19T10:00:00"));
        return value;
    }
}
