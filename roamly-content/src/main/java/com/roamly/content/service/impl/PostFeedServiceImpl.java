package com.roamly.content.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.content.entity.ContentPost;
import com.roamly.content.entity.ContentSection;
import com.roamly.content.entity.Follow;
import com.roamly.content.entity.PostLike;
import com.roamly.content.entity.PostMedia;
import com.roamly.content.entity.SectionFollow;
import com.roamly.content.enums.PostFeedSort;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.ContentPostMapper;
import com.roamly.content.mapper.ContentSectionMapper;
import com.roamly.content.mapper.FollowMapper;
import com.roamly.content.mapper.PostLikeMapper;
import com.roamly.content.mapper.PostMediaMapper;
import com.roamly.content.mapper.SectionFollowMapper;
import com.roamly.content.result.CursorPageResult;
import com.roamly.content.result.PageResult;
import com.roamly.content.service.PostCommentService;
import com.roamly.content.service.PostFeedService;
import com.roamly.content.vo.HighlightCommentVO;
import com.roamly.content.vo.PostCardVO;
import com.roamly.content.vo.PostMediaVO;
import com.roamly.content.vo.SectionVO;
import com.roamly.content.vo.UserVO;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.merchant.PostPlacementSnapshot;
import com.roamly.api.platform.PostMediaQuery;
import com.roamly.api.platform.PostMediaSummary;
import com.roamly.clients.platform.PostMediaClient;
import com.roamly.clients.merchant.ShopContentClient;
import com.roamly.content.security.ContentConsumerAuthority;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.databind.json.JsonMapper;

/** 从content权威事实构建卡片，并在本地事务之外读取跨服务摘要。 */
@Slf4j
@Service
public class PostFeedServiceImpl implements PostFeedService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String DEFAULT_SECTION_CODE = "ROAM_DAILY";
    private static final int CONTENT_PREVIEW_LIMIT = 240;
    // PostMediaQuery 每次最多允许 9 项，一页可包含多篇动态。
    private static final int MEDIA_BATCH_SIZE = 9;
    private final ContentPostMapper posts;
    private final ContentSectionMapper sections;
    private final PostMediaMapper media;
    private final PostLikeMapper likes;
    private final FollowMapper follows;
    private final SectionFollowMapper sectionFollows;
    private final ContentConsumerAuthority authority;
    private final PostMediaClient platform;
    private final ShopContentClient merchant;
    private final PostCommentService comments;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public PostFeedServiceImpl(ContentPostMapper posts, ContentSectionMapper sections,
            PostMediaMapper media, PostLikeMapper likes, FollowMapper follows,
            SectionFollowMapper sectionFollows, ContentConsumerAuthority authority,
            PostMediaClient platform, ShopContentClient merchant, PostCommentService comments,
            HttpServletRequest request) {
        this.posts = posts;
        this.sections = sections;
        this.media = media;
        this.likes = likes;
        this.follows = follows;
        this.sectionFollows = sectionFollows;
        this.authority = authority;
        this.platform = platform;
        this.merchant = merchant;
        this.comments = comments;
        this.request = request;
    }

    /** 校验分区和城市后，按最新或热门游标组装一页动态卡片。 */
    @Override
    public CursorPageResult<PostCardVO> listSectionPosts(Long sectionId, String cityCode,
            PostFeedSort sort, Long cursor, int offset, int size) {
        if (cursor == null && offset != 0) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "首次请求不能提交 offset");
        }
        ConsumerSummary current = authority.optional();
        Long currentUserId = current == null ? null : Long.valueOf(current.id());
        ContentSection section = sections.selectById(sectionId);
        if (section == null || !Integer.valueOf(1).equals(section.getStatus())) {
            throw BusinessException.notFound("SECTION_NOT_FOUND", "分区不存在或已停用");
        }
        String normalizedCity = StringUtils.hasText(cityCode) ? cityCode.trim() : null;
        if (DEFAULT_SECTION_CODE.equals(section.getCode()) && normalizedCity == null) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "漫游日常分区必须选择城市");
        }
        if (normalizedCity != null) validateCity(normalizedCity);
        if (sort == null) throw BusinessException.badRequest("INVALID_ARGUMENT", "分区排序方式不能为空");

        List<ContentPost> fetched;
        ToLongFunction<ContentPost> score;
        if (sort == PostFeedSort.HOT) {
            fetched = posts.selectSectionHot(sectionId, normalizedCity, cursor, offset, size + 1);
            score = this::hotScore;
        } else {
            LocalDateTime cursorTime = cursor == null ? null
                    : LocalDateTime.ofInstant(Instant.ofEpochMilli(cursor), ZONE);
            fetched = posts.selectSectionLatest(sectionId, normalizedCity, cursorTime, offset, size + 1);
            score = this::createdTime;
        }
        if (fetched.isEmpty()) return new CursorPageResult<>(List.of(), 0, 0, false);
        boolean hasMore = fetched.size() > size;
        List<ContentPost> page = List.copyOf(fetched.subList(0, Math.min(size, fetched.size())));
        ViewContext context = context(page, currentUserId, Map.of());
        List<PostCardVO> items = page.stream().map(value -> card(value, context)).toList();
        long nextCursor = score.applyAsLong(page.getLast());
        int same = (int) page.stream().filter(value -> score.applyAsLong(value) == nextCursor).count();
        int nextOffset = cursor != null && cursor == nextCursor ? offset + same : same;
        return new CursorPageResult<>(items, nextCursor, nextOffset, hasMore);
    }

    /** 先校验可选会话和目标用户，再按页码读取正常动态。 */
    @Override
    public PageResult<PostCardVO> listUserPosts(Long userId, int page, int size) {
        ConsumerSummary current = authority.optional();
        ConsumerSummary target = authority.summary(userId);
        return userPage(userId, page, size, current,
                Map.of(userId, new UserVO(target.id(), target.nickName(), target.icon())));
    }

    /** 当前用户由权威会话确定，不接受客户端提交用户ID。 */
    @Override
    public PageResult<PostCardVO> listMyPosts(int page, int size) {
        ConsumerSummary current = authority.require();
        Long userId = Long.valueOf(current.id());
        return userPage(userId, page, size, current,
                Map.of(userId, new UserVO(current.id(), current.nickName(), current.icon())));
    }

    /** 校验可选会话和活动门店后，按发布时间游标读取正常探店动态。 */
    @Override
    public CursorPageResult<PostCardVO> listShopPosts(Long shopId, Long cursor, int offset, int size) {
        if (cursor == null && offset != 0) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "首次请求不能提交 offset");
        }
        ConsumerSummary current = authority.optional();
        validateShop(shopId);
        LocalDateTime cursorTime = cursor == null ? null
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(cursor), ZONE);
        List<ContentPost> fetched = posts.selectShopPosts(shopId, cursorTime, offset, size + 1);
        if (fetched.isEmpty()) return new CursorPageResult<>(List.of(), 0, 0, false);
        boolean hasMore = fetched.size() > size;
        List<ContentPost> page = List.copyOf(fetched.subList(0, Math.min(size, fetched.size())));
        Long currentUserId = current == null ? null : Long.valueOf(current.id());
        ViewContext context = context(page, currentUserId, Map.of());
        List<PostCardVO> items = page.stream().map(value -> card(value, context)).toList();
        long nextCursor = createdTime(page.getLast());
        int same = (int) page.stream().filter(value -> createdTime(value) == nextCursor).count();
        int nextOffset = cursor != null && cursor == nextCursor ? offset + same : same;
        return new CursorPageResult<>(items, nextCursor, nextOffset, hasMore);
    }

    /** 校验可选会话与城市后，按热度和真实定位区县软加权返回推荐流。 */
    @Override
    public CursorPageResult<PostCardVO> listRecommendedFeed(String cityCode, Double longitude,
            Double latitude, Long cursor, int offset, int size) {
        requireCursorOffset(cursor, offset);
        ConsumerSummary current = authority.optional();
        FeedLocation location = recommendedLocation(cityCode, longitude, latitude);
        List<ContentPost> fetched = posts.selectRecommended(location.cityCode(),
                location.districtCode(), cursor, offset, size + 1);
        Long currentUserId = current == null ? null : Long.valueOf(current.id());
        return cursorPage(fetched, cursor, offset, size, currentUserId,
                value -> recommendedScore(value, location.districtCode()));
    }

    /** 以content数据库中的关注事实查询当前消费者时间线。 */
    @Override
    public CursorPageResult<PostCardVO> listFollowingFeed(Long cursor, int offset, int size) {
        requireCursorOffset(cursor, offset);
        ConsumerSummary current = authority.require();
        Long currentUserId = Long.valueOf(current.id());
        LocalDateTime cursorTime = cursor == null ? null
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(cursor), ZONE);
        List<ContentPost> fetched = posts.selectFollowing(
                currentUserId, cursorTime, offset, size + 1);
        return cursorPage(fetched, cursor, offset, size, currentUserId, this::createdTime);
    }

    private CursorPageResult<PostCardVO> cursorPage(List<ContentPost> fetched, Long cursor,
            int offset, int size, Long currentUserId, ToLongFunction<ContentPost> score) {
        if (fetched.isEmpty()) return new CursorPageResult<>(List.of(), 0, 0, false);
        boolean hasMore = fetched.size() > size;
        List<ContentPost> page = List.copyOf(fetched.subList(0, Math.min(size, fetched.size())));
        ViewContext context = context(page, currentUserId, Map.of());
        List<PostCardVO> items = page.stream().map(value -> card(value, context)).toList();
        long nextCursor = score.applyAsLong(page.getLast());
        int same = (int) page.stream().filter(value -> score.applyAsLong(value) == nextCursor).count();
        int nextOffset = cursor != null && cursor == nextCursor ? offset + same : same;
        return new CursorPageResult<>(items, nextCursor, nextOffset, hasMore);
    }

    private void requireCursorOffset(Long cursor, int offset) {
        if (cursor == null && offset != 0) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "首次请求不能提交 offset");
        }
    }

    private FeedLocation recommendedLocation(String cityCode, Double longitude, Double latitude) {
        String normalizedCity = cityCode.trim();
        Context context = context();
        if (longitude != null && latitude != null) {
            try {
                PostPlacementSnapshot snapshot = merchant.placement(false, normalizedCity, null,
                        longitude, latitude, null, context.requestId(), context.traceparent());
                return new FeedLocation(snapshot.cityCode(), snapshot.districtCode());
            } catch (FeignException exception) {
                String code = reviewedCode(exception);
                String message = reviewedMessage(exception);
                if (exception.status() == 400) throw BusinessException.badRequest(code, message);
                if (exception.status() == 404) throw BusinessException.notFound(code, message);
                log.warn("[推荐动态] merchant位置解析失败，status={}", exception.status());
                throw new BusinessException(503, "SHOP_SERVICE_UNAVAILABLE", "门店服务暂不可用");
            }
        }
        validateCity(normalizedCity);
        return new FeedLocation(normalizedCity, null);
    }

    private PageResult<PostCardVO> userPage(Long userId, int page, int size,
            ConsumerSummary current, Map<Long, UserVO> knownAuthors) {
        long total = posts.selectCount(new QueryWrapper<ContentPost>()
                .eq("user_id", userId).eq("status", 0));
        long offset = (long) (page - 1) * size;
        List<ContentPost> values = posts.selectUserPage(userId, offset, size);
        if (values.isEmpty()) return new PageResult<>(List.of(), page, size, total);
        Long currentUserId = current == null ? null : Long.valueOf(current.id());
        ViewContext context = context(values, currentUserId, knownAuthors);
        return new PageResult<>(values.stream().map(value -> card(value, context)).toList(),
                page, size, total);
    }

    private void validateCity(String cityCode) {
        Context context = context();
        try {
            merchant.city(cityCode, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            String message = reviewedMessage(exception);
            if (exception.status() == 404 && "CITY_NOT_FOUND".equals(code)) {
                throw BusinessException.notFound(code, message);
            }
            log.warn("[分区动态] merchant城市校验失败，status={}", exception.status());
            throw new BusinessException(503, "SHOP_SERVICE_UNAVAILABLE", "门店服务暂不可用");
        }
    }

    private void validateShop(Long shopId) {
        Context context = context();
        try {
            merchant.availability(shopId.toString(), context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            String message = reviewedMessage(exception);
            if (exception.status() == 404 && "SHOP_NOT_FOUND".equals(code)) {
                throw BusinessException.notFound(code, message);
            }
            log.warn("[门店动态] merchant门店校验失败，status={}", exception.status());
            throw new BusinessException(503, "SHOP_SERVICE_UNAVAILABLE", "门店服务暂不可用");
        }
    }

    private ViewContext context(List<ContentPost> values, Long currentUserId,
            Map<Long, UserVO> knownAuthors) {
        List<Long> postIds = values.stream().map(ContentPost::getId).toList();
        Set<Long> authorIds = values.stream().map(ContentPost::getUserId).collect(Collectors.toSet());
        Map<Long, UserVO> authors = new HashMap<>(knownAuthors);
        authorIds.stream().filter(id -> !authors.containsKey(id))
                .forEach(id -> authors.put(id, author(id)));

        Set<Long> sectionIds = values.stream().map(ContentPost::getSectionId).collect(Collectors.toSet());
        Map<Long, ContentSection> sectionEntities = sections.selectList(new QueryWrapper<ContentSection>()
                .in("id", sectionIds)).stream().collect(Collectors.toMap(ContentSection::getId, value -> value));

        List<PostMedia> relations = media.selectList(new QueryWrapper<PostMedia>()
                .in("post_id", postIds).orderByAsc("post_id", "sort", "id"));
        List<String> mediaIds = relations.stream().map(value -> value.getMediaAssetId().toString())
                .distinct().toList();
        Map<String, PostMediaSummary> summaries = new HashMap<>();
        if (!mediaIds.isEmpty()) {
            Context call = context();
            try {
                for (int start = 0; start < mediaIds.size(); start += MEDIA_BATCH_SIZE) {
                    int end = Math.min(start + MEDIA_BATCH_SIZE, mediaIds.size());
                    PostMediaQuery query = new PostMediaQuery(mediaIds.subList(start, end));
                    platform.summaries(query, call.requestId(), call.traceparent())
                            .forEach(value -> summaries.put(value.id(), value));
                }
            } catch (FeignException exception) {
                log.warn("[分区动态] platform媒体摘要调用失败，status={}", exception.status());
                throw new BusinessException(503, "POST_MEDIA_SERVICE_UNAVAILABLE", "动态媒体服务暂不可用");
            }
        }
        Map<Long, List<PostMediaVO>> mediaByPost = new LinkedHashMap<>();
        relations.forEach(relation -> {
            PostMediaSummary value = summaries.get(relation.getMediaAssetId().toString());
            if (value != null) mediaByPost.computeIfAbsent(relation.getPostId(), ignored -> new ArrayList<>())
                    .add(new PostMediaVO(value.id(), value.path(), value.mimeType(), value.width(), value.height()));
        });

        Set<Long> liked = new HashSet<>();
        Set<Long> followed = new HashSet<>();
        Set<Long> followedSections = new HashSet<>();
        if (currentUserId != null) {
            likes.selectList(new QueryWrapper<PostLike>().select("post_id").eq("user_id", currentUserId)
                    .in("post_id", postIds)).forEach(value -> liked.add(value.getPostId()));
            follows.selectList(new QueryWrapper<Follow>().select("follow_user_id").eq("user_id", currentUserId)
                    .in("follow_user_id", authorIds)).forEach(value -> followed.add(value.getFollowUserId()));
            followed.remove(currentUserId);
            sectionFollows.selectList(new QueryWrapper<SectionFollow>().select("section_id")
                    .eq("user_id", currentUserId).in("section_id", sectionIds))
                    .forEach(value -> followedSections.add(value.getSectionId()));
        }
        Map<Long, SectionVO> sectionViews = new HashMap<>();
        sectionEntities.forEach((id, section) -> sectionViews.put(id,
                new SectionVO(id.toString(), section.getCode(), section.getName(), section.getIcon(),
                        Integer.valueOf(1).equals(section.getAllowShopVisit()), followedSections.contains(id))));
        Map<Long, HighlightCommentVO> highlights = comments.findHighlights(postIds);
        return new ViewContext(authors, mediaByPost, liked, followed, sectionViews, highlights);
    }

    private UserVO author(Long userId) {
        try {
            ConsumerSummary value = authority.summary(userId);
            return new UserVO(value.id(), value.nickName(), value.icon());
        } catch (BusinessException exception) {
            if (exception.status() == 404 && "USER_NOT_FOUND".equals(exception.code())) {
                return new UserVO(userId.toString(), "已注销用户", "");
            }
            throw exception;
        }
    }

    private PostCardVO card(ContentPost post, ViewContext context) {
        return new PostCardVO(post.getId().toString(), context.authors().get(post.getUserId()),
                context.sections().get(post.getSectionId()), post.getTitle(),
                abbreviate(post.getContent(), CONTENT_PREVIEW_LIMIT),
                context.media().getOrDefault(post.getId(), List.of()),
                Integer.valueOf(1).equals(post.getShopVisit()), post.getCreateTime(),
                zero(post.getLikedCount()), zero(post.getCommentCount()),
                context.liked().contains(post.getId()), context.followed().contains(post.getUserId()),
                context.highlights().get(post.getId()));
    }

    private long createdTime(ContentPost value) {
        return value.getCreateTime().atZone(ZONE).toInstant().toEpochMilli();
    }
    private long hotScore(ContentPost value) {
        return value.getCreateTime().atZone(ZONE).toInstant().getEpochSecond() / 3600
                + (long) zero(value.getLikedCount()) * 1000
                + (long) zero(value.getCommentCount()) * 2000;
    }
    private long recommendedScore(ContentPost value, String districtCode) {
        long base = hotScore(value);
        return base * (districtCode != null && districtCode.equals(value.getDistrictCode()) ? 120L : 100L);
    }
    private int zero(Integer value) { return value == null ? 0 : value; }
    private String abbreviate(String value, int limit) {
        int count = value.codePointCount(0, value.length());
        return count <= limit ? value : value.substring(0, value.offsetByCodePoints(0, limit)) + "…";
    }
    private Context context() {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) requestId = UUID.randomUUID().toString();
        String trace = request.getHeader("traceparent");
        if (trace == null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        }
        return new Context(requestId, trace);
    }
    private String reviewedCode(FeignException exception) {
        try { return json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { return ""; }
    }
    private String reviewedMessage(FeignException exception) {
        try {
            String value = json.readTree(exception.contentUTF8()).path("message").asString();
            return value.isBlank() ? "请求参数错误" : value;
        } catch (RuntimeException ignored) { return "请求参数错误"; }
    }
    private record Context(String requestId, String traceparent) {}
    private record FeedLocation(String cityCode, String districtCode) {}
    private record ViewContext(Map<Long, UserVO> authors, Map<Long, List<PostMediaVO>> media,
            Set<Long> liked, Set<Long> followed, Map<Long, SectionVO> sections,
            Map<Long, HighlightCommentVO> highlights) {}
}
