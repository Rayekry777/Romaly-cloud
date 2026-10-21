package com.ray.service;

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

import com.ray.entity.ContentPost;
import com.ray.entity.ContentSection;
import com.ray.enums.PostFeedSort;
import com.ray.exception.BusinessException;
import com.ray.mapper.ContentPostMapper;
import com.ray.mapper.ContentSectionMapper;
import com.ray.mapper.FollowMapper;
import com.ray.mapper.PostLikeMapper;
import com.ray.mapper.PostMediaMapper;
import com.ray.mapper.SectionFollowMapper;
import com.ray.service.impl.PostFeedServiceImpl;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.merchant.PostPlacementSnapshot;
import com.roamly.clients.PostMediaClient;
import com.roamly.clients.ShopContentClient;
import com.roamly.content.ContentConsumerAuthority;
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
        when(merchant.placement(eq(false), eq("330100"), eq(null), eq(null), eq(null), eq(null),
                anyString(), anyString())).thenReturn(new PostPlacementSnapshot(null, "330100", null, null));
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
}
