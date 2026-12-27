package com.roamly.content.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.content.entity.ContentPost;
import com.roamly.content.entity.PostMedia;
import com.roamly.api.platform.PostMediaQuery;
import com.roamly.api.platform.PostMediaSummary;
import com.roamly.content.entity.ContentSection;
import com.roamly.content.enums.PostFeedSort;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.ContentPostMapper;
import com.roamly.content.mapper.ContentSectionMapper;
import com.roamly.content.mapper.FollowMapper;
import com.roamly.content.mapper.PostLikeMapper;
import com.roamly.content.mapper.PostMediaMapper;
import com.roamly.content.mapper.SectionFollowMapper;
import com.roamly.content.service.impl.PostFeedServiceImpl;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.merchant.CityContentSnapshot;
import com.roamly.api.merchant.PostPlacementSnapshot;
import com.roamly.api.merchant.ShopContentAvailability;
import com.roamly.clients.platform.PostMediaClient;
import com.roamly.clients.merchant.ShopContentClient;
import com.roamly.content.security.ContentConsumerAuthority;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PostFeedServiceTest {
    private final ContentPostMapper posts = org.mockito.Mockito.mock(ContentPostMapper.class);
    private final ContentSectionMapper sections = org.mockito.Mockito.mock(ContentSectionMapper.class);
    private final PostMediaMapper media = org.mockito.Mockito.mock(PostMediaMapper.class);
    private final PostLikeMapper likes = org.mockito.Mockito.mock(PostLikeMapper.class);
    private final FollowMapper follows = org.mockito.Mockito.mock(FollowMapper.class);
    private final SectionFollowMapper sectionFollows = org.mockito.Mockito.mock(SectionFollowMapper.class);
    private final ContentConsumerAuthority authority = org.mockito.Mockito.mock(ContentConsumerAuthority.class);
    private final PostMediaClient platform = org.mockito.Mockito.mock(PostMediaClient.class);
    private final ShopContentClient merchant = org.mockito.Mockito.mock(ShopContentClient.class);
    private final PostCommentService comments = org.mockito.Mockito.mock(PostCommentService.class);
    private final HttpServletRequest request = org.mockito.Mockito.mock(HttpServletRequest.class);
    private PostFeedServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PostFeedServiceImpl(posts, sections, media, likes, follows, sectionFollows,
                authority, platform, merchant, comments, request);
        when(authority.optional()).thenReturn(null);
        when(authority.summary(anyLong())).thenAnswer(invocation -> {
            Long id = invocation.getArgument(0);
            return new ConsumerSummary(id.toString(), "作者" + id, null);
        });
        when(media.selectList(any())).thenReturn(List.of());
        when(comments.findHighlights(any())).thenReturn(Map.of());
        when(request.getHeader(anyString())).thenReturn(null);
    }

    @Test
    void latestSectionPageUsesCityAuthorityAndStableCursor() {
        ContentSection section = section(1L, "ROAM_DAILY");
        when(sections.selectById(1L)).thenReturn(section);
        when(sections.selectList(any())).thenReturn(List.of(section));
        when(merchant.city(eq("330100"), anyString(), anyString()))
                .thenReturn(new CityContentSnapshot("330100"));
        ContentPost first = post(11L, 7L, LocalDateTime.of(2026, 10, 21, 12, 0));
        ContentPost second = post(10L, 8L, LocalDateTime.of(2026, 10, 21, 11, 0));
        ContentPost extra = post(9L, 9L, LocalDateTime.of(2026, 10, 21, 10, 0));
        when(posts.selectSectionLatest(eq(1L), eq("330100"), eq(null), eq(0), eq(3)))
                .thenReturn(List.of(first, second, extra));

        var page = service.listSectionPosts(1L, " 330100 ", PostFeedSort.LATEST, null, 0, 2);

        assertEquals(List.of("11", "10"), page.items().stream().map(value -> value.id()).toList());
        assertTrue(page.hasMore());
        assertEquals(LocalDateTime.of(2026, 10, 21, 11, 0).atZone(ZoneId.of("Asia/Shanghai"))
                .toInstant().toEpochMilli(), page.nextCursor());
        assertEquals(1, page.nextOffset());
        assertEquals("作者7", page.items().getFirst().author().nickName());
        assertEquals("ROAM_DAILY", page.items().getFirst().section().code());
        assertFalse(page.items().getFirst().likedByMe());
        verify(platform, never()).summaries(any(), anyString(), anyString());
    }

    @Test
    void batchesMediaAcrossPostsAndKeepsPhotoOrder() {
        var time = LocalDateTime.of(2026, 10, 21, 12, 0);
        when(posts.selectCount(any())).thenReturn(2L);
        when(posts.selectUserPage(7L, 0L, 10)).thenReturn(List.of(post(11L, 7L, time), post(12L, 7L, time)));
        when(sections.selectList(any())).thenReturn(List.of(section(1L, "ROAM_DAILY")));
        when(media.selectList(any())).thenReturn(java.util.stream.LongStream.rangeClosed(1, 10)
                .mapToObj(id -> {
                    PostMedia relation = new PostMedia();
                    relation.setPostId(id <= 5 ? 11L : 12L);
                    relation.setMediaAssetId(id);
                    return relation;
                }).toList());
        var batches = new java.util.ArrayList<Integer>();
        when(platform.summaries(any(), anyString(), anyString())).thenAnswer(invocation -> {
            PostMediaQuery query = invocation.getArgument(0);
            batches.add(query.mediaIds().size());
            return query.mediaIds().reversed().stream()
                    .map(id -> new PostMediaSummary(id, "/" + id, "image/jpeg", 100, 100)).toList();
        });
        var page = service.listUserPosts(7L, 1, 10);
        assertEquals(List.of(9, 1), batches);
        assertEquals(List.of("6", "7", "8", "9", "10"),
                page.items().getLast().media().stream().map(item -> item.id()).toList());
    }

    @Test
    void dailySectionRequiresCityBeforeQueryingPosts() {
        when(sections.selectById(1L)).thenReturn(section(1L, "ROAM_DAILY"));
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.listSectionPosts(1L, " ", PostFeedSort.LATEST, null, 0, 10));
        assertEquals(400, error.status());
        assertEquals("INVALID_ARGUMENT", error.code());
        verify(posts, never()).selectSectionLatest(anyLong(), any(), any(), anyInt(), anyInt());
    }

    @Test
    void firstPageRejectsOffsetWithoutCursor() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.listSectionPosts(1L, "330100", PostFeedSort.HOT, null, 1, 10));
        assertEquals("INVALID_ARGUMENT", error.code());
        verify(sections, never()).selectById(anyLong());
    }

    @Test
    void userPageRequiresIdentityAndUsesStablePageOrder() {
        when(authority.summary(7L)).thenReturn(new ConsumerSummary("7", "目标用户", "/avatar.png"));
        when(posts.selectCount(any())).thenReturn(2L);
        when(posts.selectUserPage(7L, 0L, 10)).thenReturn(List.of(
                post(12L, 7L, LocalDateTime.of(2026, 10, 21, 12, 0)),
                post(11L, 7L, LocalDateTime.of(2026, 10, 21, 11, 0))));
        when(sections.selectList(any())).thenReturn(List.of(section(1L, "ROAM_DAILY")));

        var page = service.listUserPosts(7L, 1, 10);

        assertEquals(2, page.total());
        assertEquals(List.of("12", "11"), page.items().stream().map(value -> value.id()).toList());
        assertEquals("目标用户", page.items().getFirst().author().nickName());
        assertEquals("ROAM_DAILY", page.items().getFirst().section().code());
    }

    @Test
    void missingUserStopsBeforeContentQuery() {
        when(authority.summary(99L)).thenThrow(BusinessException.notFound("USER_NOT_FOUND", "用户不存在"));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.listUserPosts(99L, 1, 10));

        assertEquals("USER_NOT_FOUND", error.code());
        verify(posts, never()).selectCount(any());
    }

    @Test
    void shopPageRequiresActiveAuthorityAndUsesStableCursor() {
        when(merchant.availability(eq("4"), anyString(), anyString()))
                .thenReturn(new ShopContentAvailability("4"));
        ContentPost first = shopPost(15L, 7L, LocalDateTime.of(2026, 10, 21, 12, 0));
        ContentPost second = shopPost(14L, 8L, LocalDateTime.of(2026, 10, 21, 11, 0));
        ContentPost extra = shopPost(13L, 9L, LocalDateTime.of(2026, 10, 21, 10, 0));
        when(posts.selectShopPosts(eq(4L), eq(null), eq(0), eq(3)))
                .thenReturn(List.of(first, second, extra));
        when(sections.selectList(any())).thenReturn(List.of(section(1L, "ROAM_DAILY")));

        var page = service.listShopPosts(4L, null, 0, 2);

        assertEquals(List.of("15", "14"), page.items().stream().map(value -> value.id()).toList());
        assertTrue(page.hasMore());
        assertEquals(LocalDateTime.of(2026, 10, 21, 11, 0).atZone(ZoneId.of("Asia/Shanghai"))
                .toInstant().toEpochMilli(), page.nextCursor());
        assertEquals(1, page.nextOffset());
        verify(merchant).availability(eq("4"), anyString(), anyString());
    }

    @Test
    void shopFirstPageRejectsOffsetBeforeAuthorityCall() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.listShopPosts(4L, null, 1, 10));

        assertEquals("INVALID_ARGUMENT", error.code());
        verify(merchant, never()).availability(anyString(), anyString(), anyString());
    }

    @Test
    void recommendedFeedUsesCityAuthorityAndHotCursor() {
        when(merchant.city(eq("330100"), anyString(), anyString()))
                .thenReturn(new CityContentSnapshot("330100"));
        ContentPost first = post(21L, 7L, LocalDateTime.of(2026, 10, 21, 12, 0));
        first.setLikedCount(5);
        ContentPost second = post(20L, 8L, LocalDateTime.of(2026, 10, 21, 11, 0));
        second.setLikedCount(3);
        ContentPost extra = post(19L, 9L, LocalDateTime.of(2026, 10, 21, 10, 0));
        when(posts.selectRecommended("330100", null, null, 0, 3))
                .thenReturn(List.of(first, second, extra));
        when(sections.selectList(any())).thenReturn(List.of(section(1L, "ROAM_DAILY")));

        var page = service.listRecommendedFeed(" 330100 ", null, null, null, 0, 2);

        assertEquals(List.of("21", "20"), page.items().stream().map(value -> value.id()).toList());
        assertTrue(page.hasMore());
        assertEquals(1, page.nextOffset());
        verify(merchant).city(eq("330100"), anyString(), anyString());
        verify(posts).selectRecommended("330100", null, null, 0, 3);
    }

    @Test
    void recommendedFeedUsesResolvedDistrictAsSoftWeight() {
        when(merchant.placement(eq(false), eq("330100"), eq(null), eq(101.749746),
                eq(36.742782), eq(null), anyString(), anyString()))
                .thenReturn(new PostPlacementSnapshot(null, "630100", "630105", "西宁 · 城北区"));
        ContentPost district = post(22L, 7L, LocalDateTime.of(2026, 10, 21, 12, 0));
        district.setDistrictCode("630105");
        ContentPost other = post(23L, 8L, LocalDateTime.of(2026, 10, 21, 13, 0));
        other.setDistrictCode("630106");
        when(posts.selectRecommended("630100", "630105", null, 0, 3))
                .thenReturn(List.of(district, other));
        when(sections.selectList(any())).thenReturn(List.of(section(1L, "ROAM_DAILY")));

        var page = service.listRecommendedFeed(
                "330100", 101.749746, 36.742782, null, 0, 2);

        assertEquals(List.of("22", "23"), page.items().stream().map(value -> value.id()).toList());
        verify(posts).selectRecommended("630100", "630105", null, 0, 3);
    }

    @Test
    void followingFeedRequiresConsumerAndAccumulatesEqualTimestampOffset() {
        LocalDateTime time = LocalDateTime.of(2026, 10, 21, 12, 0);
        long cursor = time.atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
        when(authority.require()).thenReturn(new ConsumerSummary("7", "当前用户", null));
        when(posts.selectFollowing(eq(7L), any(), eq(2), eq(3)))
                .thenReturn(List.of(post(24L, 8L, time), post(23L, 9L, time)));
        when(sections.selectList(any())).thenReturn(List.of(section(1L, "ROAM_DAILY")));

        var page = service.listFollowingFeed(cursor, 2, 2);

        assertEquals(cursor, page.nextCursor());
        assertEquals(4, page.nextOffset());
        assertFalse(page.hasMore());
        verify(authority).require();
    }

    @Test
    void feedFirstPageRejectsOffsetBeforeRemoteCalls() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.listRecommendedFeed("330100", null, null, null, 1, 10));

        assertEquals("INVALID_ARGUMENT", error.code());
        verify(authority, never()).optional();
        verify(merchant, never()).city(anyString(), anyString(), anyString());
    }

    private ContentSection section(Long id, String code) {
        ContentSection value = new ContentSection();
        value.setId(id); value.setCode(code); value.setName("分区"); value.setStatus(1);
        value.setAllowShopVisit(0);
        return value;
    }

    private ContentPost post(Long id, Long authorId, LocalDateTime created) {
        ContentPost value = new ContentPost();
        value.setId(id); value.setUserId(authorId); value.setSectionId(1L); value.setShopVisit(0);
        value.setContent("正文"); value.setLikedCount(0); value.setCommentCount(0);
        value.setStatus(0); value.setCreateTime(created);
        return value;
    }

    private ContentPost shopPost(Long id, Long authorId, LocalDateTime created) {
        ContentPost value = post(id, authorId, created);
        value.setShopVisit(1);
        value.setShopId(4L);
        return value;
    }
}
