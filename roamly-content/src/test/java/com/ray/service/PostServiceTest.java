package com.ray.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ray.entity.ContentPost;
import com.ray.dto.PostUpdateDTO;
import com.ray.entity.ContentSection;
import com.ray.entity.PostMedia;
import com.ray.exception.BusinessException;
import com.ray.mapper.ContentSectionMapper;
import com.ray.mapper.FollowMapper;
import com.ray.mapper.ContentPostMapper;
import com.ray.mapper.PostLikeMapper;
import com.ray.mapper.PostMediaMapper;
import com.ray.service.impl.PostServiceImpl;
import com.ray.service.impl.PostMediaGateway;
import com.ray.service.impl.PostMediaChangeStore;
import com.ray.service.impl.PostUpdateTransaction;
import com.roamly.api.merchant.ShopContentSummary;
import com.roamly.api.platform.PostMediaSummary;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.identity.ConsumerContentProfile;
import com.roamly.api.merchant.PostPlacementSnapshot;
import com.roamly.api.platform.PostMediaBindingSnapshot;
import com.roamly.clients.PostMediaClient;
import com.roamly.clients.ShopContentClient;
import com.roamly.content.ContentConsumerAuthority;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class PostServiceTest {
    private final ContentPostMapper posts = org.mockito.Mockito.mock(ContentPostMapper.class);
    private final ContentSectionMapper sections = org.mockito.Mockito.mock(ContentSectionMapper.class);
    private final PostMediaMapper media = org.mockito.Mockito.mock(PostMediaMapper.class);
    private final PostLikeMapper likes = org.mockito.Mockito.mock(PostLikeMapper.class);
    private final FollowMapper follows = org.mockito.Mockito.mock(FollowMapper.class);
    private final ContentConsumerAuthority authority = org.mockito.Mockito.mock(ContentConsumerAuthority.class);
    private final PostMediaClient platform = org.mockito.Mockito.mock(PostMediaClient.class);
    private final ShopContentClient merchant = org.mockito.Mockito.mock(ShopContentClient.class);
    private final PostMediaGateway mediaGateway = org.mockito.Mockito.mock(PostMediaGateway.class);
    private final PostMediaChangeStore mediaChanges = org.mockito.Mockito.mock(PostMediaChangeStore.class);
    private final PostUpdateTransaction postUpdates = org.mockito.Mockito.mock(PostUpdateTransaction.class);
    private final HttpServletRequest request = org.mockito.Mockito.mock(HttpServletRequest.class);
    private final PlatformTransactionManager transactionManager =
            org.mockito.Mockito.mock(PlatformTransactionManager.class);
    private PostServiceImpl service;

    @BeforeEach
    void setUp() {
        when(authority.require()).thenReturn(new ConsumerSummary("7", "作者", null));
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(request.getHeader("X-Roamly-Request-Id")).thenReturn("post-detail-request");
        when(request.getHeader("traceparent"))
                .thenReturn("00-62345678901234567890123456789012-6234567890123456-01");
        when(mediaGateway.traceId()).thenReturn("post-update-request");
        service = new PostServiceImpl(posts, sections, media, likes, follows, authority,
                platform, merchant, request, new TransactionTemplate(transactionManager),
                mediaGateway, mediaChanges, postUpdates);
    }

    @Test
    void anonymousDetailUsesHistoricalSectionAndAuthoritativeSummaries() {
        ContentPost post = post(9L, 0);
        post.setSectionId(3L); post.setShopVisit(1); post.setShopId(4L);
        post.setTitle("标题"); post.setContent("完整正文"); post.setLikedCount(null);
        post.setCommentCount(2); post.setCreateTime(LocalDateTime.of(2026, 10, 1, 12, 0));
        when(posts.selectById(8L)).thenReturn(post);
        when(authority.optional()).thenReturn(null);
        when(authority.summary(9L)).thenReturn(new ConsumerSummary("9", "作者", "/author.png"));
        ContentSection section = new ContentSection();
        section.setId(3L); section.setCode("SHOP_STORIES"); section.setName("探店故事");
        section.setIcon("/section.png"); section.setAllowShopVisit(1); section.setStatus(0);
        when(sections.selectById(3L)).thenReturn(section);
        PostMedia second = relation(8L, 12L, 1); PostMedia first = relation(8L, 11L, 0);
        when(media.selectList(any())).thenReturn(List.of(first, second));
        when(platform.summaries(any(), any(), any())).thenReturn(List.of(
                new PostMediaSummary("11", "/one.jpg", "image/jpeg", 100, 200),
                new PostMediaSummary("12", "/two.jpg", "image/jpeg", 300, 400)));
        when(merchant.summary("4", "post-detail-request",
                "00-62345678901234567890123456789012-6234567890123456-01"))
                .thenReturn(new ShopContentSummary("4", "门店", "1", "/shop.jpg", "地址", 49));

        var detail = service.get(8L);

        assertEquals("8", detail.id());
        assertEquals("作者", detail.author().nickName());
        assertEquals("3", detail.section().id());
        assertEquals(false, detail.section().followedByMe());
        assertEquals(List.of("11", "12"), detail.media().stream().map(value -> value.id()).toList());
        assertEquals("4", detail.shop().id());
        assertEquals(0, detail.likedCount());
        assertEquals(2, detail.commentCount());
        assertEquals(false, detail.likedByMe());
        assertEquals(false, detail.followingAuthor());
        assertEquals(false, detail.editable());
        assertEquals("HOT", detail.defaultCommentSort());
        verify(likes, never()).selectCount(any());
        verify(follows, never()).selectCount(any());
    }

    @Test
    void authenticatedAuthorGetsViewerFlagsWithoutSelfFollowLookup() {
        ContentPost post = post(7L, 0);
        post.setSectionId(1L); post.setShopVisit(0); post.setLikedCount(1); post.setCommentCount(0);
        when(posts.selectById(8L)).thenReturn(post);
        when(authority.optional()).thenReturn(new ConsumerSummary("7", "作者", null));
        when(authority.summary(7L)).thenReturn(new ConsumerSummary("7", "作者", null));
        when(likes.selectCount(any())).thenReturn(1L);
        when(media.selectList(any())).thenReturn(List.of());

        var detail = service.get(8L);

        assertEquals(true, detail.likedByMe());
        assertEquals(false, detail.followingAuthor());
        assertEquals(true, detail.editable());
        assertEquals(true, detail.deletable());
        verify(follows, never()).selectCount(any());
        verify(platform, never()).summaries(any(), any(), any());
        verify(merchant, never()).summary(any(), any(), any());
    }

    @Test
    void authenticatedNonAuthorGetsLikeAndFollowFlagsWithoutEditPermission() {
        ContentPost post = post(9L, 0);
        post.setSectionId(1L); post.setShopVisit(0); post.setLikedCount(1); post.setCommentCount(2);
        when(posts.selectById(8L)).thenReturn(post);
        when(authority.optional()).thenReturn(new ConsumerSummary("7", "浏览者", null));
        when(authority.summary(9L)).thenReturn(new ConsumerSummary("9", "作者", null));
        when(likes.selectCount(any())).thenReturn(1L);
        when(follows.selectCount(any())).thenReturn(1L);
        when(media.selectList(any())).thenReturn(List.of());

        var detail = service.get(8L);

        assertEquals(true, detail.likedByMe());
        assertEquals(true, detail.followingAuthor());
        assertEquals(false, detail.editable());
        assertEquals(false, detail.deletable());
        verify(likes).selectCount(any());
        verify(follows).selectCount(any());
    }

    @Test
    void missingAuthorUsesDeletedUserPlaceholder() {
        ContentPost post = post(9L, 0);
        post.setSectionId(1L); post.setShopVisit(0);
        when(posts.selectById(8L)).thenReturn(post);
        when(authority.optional()).thenReturn(null);
        when(authority.summary(9L)).thenThrow(BusinessException.notFound("USER_NOT_FOUND", "用户不存在"));
        when(media.selectList(any())).thenReturn(List.of());

        var detail = service.get(8L);

        assertEquals("9", detail.author().id());
        assertEquals("已注销用户", detail.author().nickName());
        assertEquals("", detail.author().icon());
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

    @Test
    void updatePreparesThenCommitsMediaAroundLocalTransaction() {
        ContentPost before = post(7L, 0);
        before.setSectionId(1L); before.setShopVisit(0); before.setCityCode("310100");
        before.setContent("旧正文");
        ContentPost after = post(7L, 0);
        after.setSectionId(1L); after.setShopVisit(0); after.setCityCode("310100");
        after.setContent("更新正文"); after.setLikedCount(0); after.setCommentCount(0);
        after.setCreateTime(LocalDateTime.of(2026, 10, 20, 12, 0));
        when(posts.selectById(8L)).thenReturn(before, after);
        ContentSection daily = new ContentSection();
        daily.setId(1L); daily.setCode("ROAM_DAILY"); daily.setStatus(1); daily.setAllowShopVisit(0);
        when(sections.selectOne(any())).thenReturn(daily);
        when(authority.contentProfile(7L)).thenReturn(new ConsumerContentProfile("7", "310100"));
        when(merchant.placement(false, "310100", null, null, null, null,
                "post-detail-request", "00-62345678901234567890123456789012-6234567890123456-01"))
                .thenReturn(new PostPlacementSnapshot(null, "310100", null, null));
        when(mediaGateway.prepare(any(), any())).thenReturn(
                new PostMediaBindingSnapshot("8", "post:8:e3b0c44298fc1c149afbf4c8996fb924", "PREPARED", List.of()));
        when(mediaGateway.commit(any(), any())).thenReturn(
                new PostMediaBindingSnapshot("8", "post:8:e3b0c44298fc1c149afbf4c8996fb924", "COMMITTED", List.of()));
        when(postUpdates.update(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(after);
        when(authority.optional()).thenReturn(new ConsumerSummary("7", "作者", null));
        when(authority.summary(7L)).thenReturn(new ConsumerSummary("7", "作者", null));
        when(media.selectList(any())).thenReturn(List.of());

        var result = service.update(8L, new PostUpdateDTO(" ", " 更新正文 ", List.of(), false,
                null, null, null, null, null));

        assertEquals("更新正文", result.content());
        InOrder order = inOrder(mediaGateway, postUpdates, mediaChanges);
        order.verify(mediaGateway).prepare(any(), any());
        order.verify(postUpdates).update(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        order.verify(mediaGateway).commit(any(), any());
        order.verify(mediaChanges).confirm(any(), any());
    }

    private ContentPost post(Long userId, int status) {
        ContentPost post = new ContentPost();
        post.setId(8L);
        post.setUserId(userId);
        post.setStatus(status);
        return post;
    }

    private PostMedia relation(Long postId, Long mediaId, int sort) {
        PostMedia relation = new PostMedia();
        relation.setPostId(postId); relation.setMediaAssetId(mediaId); relation.setSort(sort);
        return relation;
    }
}
