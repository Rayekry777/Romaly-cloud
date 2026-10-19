package com.ray.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ray.entity.ContentPost;
import com.ray.entity.ContentSection;
import com.ray.entity.Follow;
import com.ray.entity.PostLike;
import com.ray.entity.PostMedia;
import com.ray.exception.BusinessException;
import com.ray.mapper.ContentSectionMapper;
import com.ray.mapper.ContentPostMapper;
import com.ray.mapper.FollowMapper;
import com.ray.mapper.PostLikeMapper;
import com.ray.mapper.PostMediaMapper;
import com.ray.service.PostService;
import com.ray.vo.PostDetailVO;
import com.ray.vo.PostMediaVO;
import com.ray.vo.SectionVO;
import com.ray.vo.ShopSummaryVO;
import com.ray.vo.UserVO;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.merchant.ShopContentSummary;
import com.roamly.api.platform.PostMediaQuery;
import com.roamly.content.ContentConsumerAuthority;
import com.roamly.clients.PostMediaClient;
import com.roamly.clients.ShopContentClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 查询动态时在事务外读取跨服务摘要，维护状态时只使用content本地短事务。 */
@Slf4j
@Service
public class PostServiceImpl implements PostService {
    private static final int NORMAL = 0;

    private final ContentPostMapper posts;
    private final ContentSectionMapper sections;
    private final PostMediaMapper postMedia;
    private final PostLikeMapper likes;
    private final FollowMapper follows;
    private final ContentConsumerAuthority authority;
    private final PostMediaClient platform;
    private final ShopContentClient merchant;
    private final HttpServletRequest request;
    private final TransactionTemplate transactions;
    private final JsonMapper json = JsonMapper.builder().build();

    public PostServiceImpl(ContentPostMapper posts, ContentSectionMapper sections,
            PostMediaMapper postMedia, PostLikeMapper likes, FollowMapper follows,
            ContentConsumerAuthority authority, PostMediaClient platform, ShopContentClient merchant,
            HttpServletRequest request, TransactionTemplate transactions) {
        this.posts = posts;
        this.sections = sections;
        this.postMedia = postMedia;
        this.likes = likes;
        this.follows = follows;
        this.authority = authority;
        this.platform = platform;
        this.merchant = merchant;
        this.request = request;
        this.transactions = transactions;
    }

    /** 先读取content事实，再在不持有数据库事务时组装跨服务摘要。 */
    @Override
    public PostDetailVO get(Long postId) {
        ContentPost post = visible(postId);
        ConsumerSummary current = authority.optional();
        Long currentUserId = current == null ? null : Long.valueOf(current.id());
        boolean author = currentUserId != null && currentUserId.equals(post.getUserId());
        Context context = context();
        return new PostDetailVO(
                post.getId().toString(), author(post.getUserId()), section(post.getSectionId()),
                post.getTitle(), post.getContent(), media(post.getId(), context),
                Integer.valueOf(1).equals(post.getShopVisit()), shop(post.getShopId(), context),
                post.getCreateTime(), zero(post.getLikedCount()), zero(post.getCommentCount()),
                currentUserId != null && likes.selectCount(new QueryWrapper<PostLike>()
                        .eq("post_id", postId).eq("user_id", currentUserId)) > 0,
                currentUserId != null && !author
                        && follows.selectCount(new QueryWrapper<Follow>()
                                .eq("user_id", currentUserId)
                                .eq("follow_user_id", post.getUserId())) > 0,
                author, author, "HOT");
    }

    /** 校验作者后条件更新动态状态；互动事实和媒体关系继续保留用于审计。 */
    @Override
    public void delete(Long postId) {
        Long userId = Long.valueOf(authority.require().id());
        transactions.executeWithoutResult(status -> {
            ContentPost post = posts.selectOne(new QueryWrapper<ContentPost>()
                    .eq("id", postId)
                    .eq("status", NORMAL)
                    .last("FOR UPDATE"));
            if (post == null) {
                throw BusinessException.notFound("POST_NOT_FOUND", "动态不存在或不可见");
            }
            if (!userId.equals(post.getUserId())) {
                throw new BusinessException(403, "FORBIDDEN", "只有作者可以修改或删除动态");
            }
            int affected = posts.deleteVisiblePost(postId);
            if (affected != 1) {
                throw new BusinessException(409, "POST_STATUS_CONFLICT", "动态状态已变化，请重试");
            }
        });
    }

    private ContentPost visible(Long postId) {
        ContentPost post = posts.selectById(postId);
        if (post == null || !Integer.valueOf(NORMAL).equals(post.getStatus())) {
            throw BusinessException.notFound("POST_NOT_FOUND", "动态不存在或不可见");
        }
        return post;
    }

    private UserVO author(Long userId) {
        try {
            ConsumerSummary summary = authority.summary(userId);
            return new UserVO(summary.id(), summary.nickName(), summary.icon());
        } catch (BusinessException exception) {
            if (exception.status() == 404 && "USER_NOT_FOUND".equals(exception.code())) {
                return new UserVO(userId.toString(), "已注销用户", "");
            }
            throw exception;
        }
    }

    private SectionVO section(Long sectionId) {
        ContentSection section = sections.selectById(sectionId);
        if (section == null) return null;
        return new SectionVO(section.getId().toString(), section.getCode(), section.getName(), section.getIcon(),
                Integer.valueOf(1).equals(section.getAllowShopVisit()), false);
    }

    private List<PostMediaVO> media(Long postId, Context context) {
        List<String> mediaIds = postMedia.selectList(new QueryWrapper<PostMedia>()
                        .eq("post_id", postId).orderByAsc("sort", "id"))
                .stream().map(relation -> relation.getMediaAssetId().toString()).toList();
        if (mediaIds.isEmpty()) return List.of();
        try {
            return platform.summaries(new PostMediaQuery(mediaIds), context.requestId(), context.traceparent())
                    .stream().map(value -> new PostMediaVO(value.id(), value.path(), value.mimeType(),
                            value.width(), value.height())).toList();
        } catch (FeignException exception) {
            throw unavailable("POST_MEDIA_SERVICE_UNAVAILABLE", "动态媒体服务暂不可用", exception);
        }
    }

    private ShopSummaryVO shop(Long shopId, Context context) {
        if (shopId == null) return null;
        try {
            ShopContentSummary value = merchant.summary(
                    shopId.toString(), context.requestId(), context.traceparent());
            return new ShopSummaryVO(value.id(), value.name(), value.typeId(), value.cover(),
                    value.address(), value.score());
        } catch (FeignException exception) {
            if (exception.status() == 404 && "SHOP_NOT_FOUND".equals(reviewedCode(exception))) return null;
            throw unavailable("SHOP_SERVICE_UNAVAILABLE", "门店服务暂不可用", exception);
        }
    }

    private BusinessException unavailable(String code, String message, FeignException exception) {
        log.warn("[动态详情] 下游摘要调用失败，code={}，status={}", code, exception.status());
        return new BusinessException(503, code, message);
    }

    private String reviewedCode(FeignException exception) {
        try { return json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { return ""; }
    }

    private Context context() {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) {
            requestId = UUID.randomUUID().toString();
        }
        String trace = request.getHeader("traceparent");
        if (trace == null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        }
        return new Context(requestId, trace);
    }

    private int zero(Integer value) {
        return value == null ? 0 : value;
    }

    private record Context(String requestId, String traceparent) {}
}
