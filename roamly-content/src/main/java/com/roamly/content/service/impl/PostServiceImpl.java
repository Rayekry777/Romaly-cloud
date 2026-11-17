package com.roamly.content.service.impl;

import com.roamly.content.client.PostMediaGateway;
import com.roamly.content.repository.PostMediaChangeStore;
import com.roamly.content.transaction.PostUpdateTransaction;
import com.roamly.content.transaction.PostCreateTransaction;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.content.entity.ContentPost;
import com.roamly.content.dto.PostCreateDTO;
import com.roamly.content.dto.PostUpdateDTO;
import com.roamly.content.entity.ContentSection;
import com.roamly.content.entity.Follow;
import com.roamly.content.entity.PostLike;
import com.roamly.content.entity.PostMedia;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.ContentSectionMapper;
import com.roamly.content.mapper.ContentPostMapper;
import com.roamly.content.mapper.FollowMapper;
import com.roamly.content.mapper.PostLikeMapper;
import com.roamly.content.mapper.PostMediaMapper;
import com.roamly.content.service.PostService;
import com.roamly.content.vo.PostDetailVO;
import com.roamly.content.vo.PostMediaVO;
import com.roamly.content.vo.SectionVO;
import com.roamly.content.vo.ShopSummaryVO;
import com.roamly.content.vo.UserVO;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.merchant.ShopContentSummary;
import com.roamly.api.merchant.PostPlacementSnapshot;
import com.roamly.api.platform.PostMediaBindingCommand;
import com.roamly.api.platform.PostMediaBindingSnapshot;
import com.roamly.api.platform.PostMediaOperationCommand;
import com.roamly.api.platform.PostMediaQuery;
import com.roamly.content.security.ContentConsumerAuthority;
import com.roamly.clients.platform.PostMediaClient;
import com.roamly.clients.merchant.ShopContentClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** 查询动态时在事务外读取跨服务摘要，维护状态时只使用content本地短事务。 */
@Slf4j
@Service
public class PostServiceImpl implements PostService {
    private static final int NORMAL = 0;
    private static final String DEFAULT_SECTION_CODE = "ROAM_DAILY";

    private final ContentPostMapper posts;
    private final ContentSectionMapper sections;
    private final PostMediaMapper postMedia;
    private final PostLikeMapper likes;
    private final FollowMapper follows;
    private final ContentConsumerAuthority authority;
    private final PostMediaClient platform;
    private final ShopContentClient merchant;
    private final PostMediaGateway mediaGateway;
    private final PostMediaChangeStore mediaChanges;
    private final PostUpdateTransaction postUpdates;
    private final PostCreateTransaction postCreates;
    private final IdentifierGenerator identifiers;
    private final HttpServletRequest request;
    private final TransactionTemplate transactions;
    private final JsonMapper json = JsonMapper.builder().build();

    public PostServiceImpl(ContentPostMapper posts, ContentSectionMapper sections,
            PostMediaMapper postMedia, PostLikeMapper likes, FollowMapper follows,
            ContentConsumerAuthority authority, PostMediaClient platform, ShopContentClient merchant,
            HttpServletRequest request, TransactionTemplate transactions, PostMediaGateway mediaGateway,
            PostMediaChangeStore mediaChanges, PostUpdateTransaction postUpdates,
            PostCreateTransaction postCreates, IdentifierGenerator identifiers) {
        this.posts = posts;
        this.sections = sections;
        this.postMedia = postMedia;
        this.likes = likes;
        this.follows = follows;
        this.authority = authority;
        this.platform = platform;
        this.merchant = merchant;
        this.mediaGateway = mediaGateway;
        this.mediaChanges = mediaChanges;
        this.postUpdates = postUpdates;
        this.postCreates = postCreates;
        this.identifiers = identifiers;
        this.request = request;
        this.transactions = transactions;
    }

    /** 预分配动态ID后在远程媒体准备与本地创建事务之间编排发布。 */
    @Override
    public Long create(PostCreateDTO value) {
        Long userId = Long.valueOf(authority.require().id());
        PostUpdateTransaction.Placement placement = resolvePlacement(new PostUpdateDTO(
                value.title(), value.content(), value.mediaIds(), value.shopVisit(),
                value.sectionId(), value.shopId(), value.longitude(), value.latitude(), value.locationLabel()), userId);
        List<Long> target = parseMediaIds(value.mediaIds());
        String title = normalizeTitle(value.title());
        String content = value.content().trim();
        Long postId = identifiers.nextId(new ContentPost()).longValue();
        if (postId <= 0) throw new IllegalStateException("动态ID生成失败");
        String operationId = operationId(postId, target);
        String requestFingerprint = requestFingerprint(placement, title, content, target);
        String eventId = UUID.randomUUID().toString();
        PostMediaBindingSnapshot prepared = prepare(postId, userId, target, operationId, eventId);
        try {
            postCreates.create(postId, userId, placement, title, content, target,
                    operationId, requestFingerprint, eventId, mediaGateway.traceId());
        } catch (RuntimeException exception) {
            if ("PREPARED".equals(prepared.state())) {
                try {
                    mediaGateway.rollback("post-create-rollback-" + eventId,
                            new PostMediaOperationCommand(postId.toString(), operationId));
                } catch (RuntimeException recoveryFailure) {
                    log.warn("[动态发布] 本地事务失败后的媒体回滚未完成，postId={}，type={}",
                            postId, recoveryFailure.getClass().getSimpleName());
                }
            }
            throw exception;
        }
        confirmCreated(postId, target, operationId, eventId);
        log.info("[动态发布] 创建成功，postId={}，userId={}", postId, userId);
        return postId;
    }

    private void confirmCreated(Long postId, List<Long> target, String operationId, String eventId) {
        try {
            commit(postId, target, operationId, eventId);
        } catch (BusinessException failure) {
            PostMediaBindingSnapshot snapshot = mediaGateway.snapshot(
                    new PostMediaOperationCommand(postId.toString(), operationId));
            requireMedia(snapshot, postId, target);
            if (!"COMMITTED".equals(snapshot.state())) throw failure;
        }
        mediaChanges.confirm(eventId, operationId);
    }

    /** 在远程媒体准备和本地短事务之间编排完整更新，并支持提交后重试恢复。 */
    @Override
    public PostDetailVO update(Long postId, PostUpdateDTO value) {
        Long userId = Long.valueOf(authority.require().id());
        ContentPost current = visible(postId);
        if (!userId.equals(current.getUserId())) {
            throw new BusinessException(403, "FORBIDDEN", "只有作者可以修改或删除动态");
        }
        List<Long> target = parseMediaIds(value.mediaIds());
        String title = normalizeTitle(value.title());
        String content = value.content().trim();
        PostUpdateTransaction.Placement placement = resolvePlacement(value, userId);
        String operationId = operationId(postId, target);
        String requestFingerprint = requestFingerprint(placement, title, content, target);
        PostMediaChangeStore.PendingChange pending = mediaChanges.findUnconfirmed(postId);
        if (pending != null && pending.operationId().equals(operationId)
                && pending.requestFingerprint().equals(requestFingerprint)
                && pending.mediaIds().equals(target) && matches(current, placement, title, content, target)) {
            PostMediaBindingSnapshot recovered = mediaGateway.snapshot(
                    new PostMediaOperationCommand(postId.toString(), operationId));
            if ("PREPARED".equals(recovered.state())) {
                recovered = commit(postId, target, operationId, pending.eventId());
            }
            if (!"COMMITTED".equals(recovered.state())) {
                throw new BusinessException(503, "PLATFORM_MEDIA_RECOVERY_REQUIRED", "动态媒体状态需要恢复");
            }
            mediaChanges.confirm(pending.eventId(), operationId);
            return get(postId);
        }

        String eventId = UUID.randomUUID().toString();
        PostMediaBindingSnapshot prepared = prepare(postId, userId, target, operationId, eventId);
        try {
            postUpdates.update(postId, userId, placement, title, content, target,
                    operationId, requestFingerprint, eventId, mediaGateway.traceId());
        } catch (RuntimeException exception) {
            if ("PREPARED".equals(prepared.state())) {
                try {
                    mediaGateway.rollback("post-rollback-" + eventId,
                            new PostMediaOperationCommand(postId.toString(), operationId));
                } catch (RuntimeException recoveryFailure) {
                    log.warn("[动态更新] 本地事务失败后的媒体回滚未完成，postId={}，type={}",
                            postId, recoveryFailure.getClass().getSimpleName());
                }
            }
            throw exception;
        }
        commit(postId, target, operationId, eventId);
        mediaChanges.confirm(eventId, operationId);
        log.info("[动态维护] 更新成功，postId={}，userId={}", postId, userId);
        return get(postId);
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

    private PostUpdateTransaction.Placement resolvePlacement(PostUpdateDTO value, Long userId) {
        Context context = context();
        if (!Boolean.TRUE.equals(value.shopVisit())) {
            if (StringUtils.hasText(value.sectionId()) || StringUtils.hasText(value.shopId())) {
                throw BusinessException.badRequest("INVALID_ARGUMENT", "普通动态不能提交分区或商户");
            }
            ContentSection section = sections.selectOne(new QueryWrapper<ContentSection>()
                    .eq("code", DEFAULT_SECTION_CODE).eq("status", 1));
            if (section == null) {
                throw new BusinessException(500, "DEFAULT_SECTION_MISSING", "默认分区未正确配置");
            }
            String cityCode = authority.contentProfile(userId).currentCityCode();
            PostPlacementSnapshot placement = placement(false, cityCode, null, value, context);
            return new PostUpdateTransaction.Placement(section.getId(), 0, null,
                    placement.cityCode(), placement.districtCode(), placement.locationLabel());
        }
        if (!StringUtils.hasText(value.sectionId()) || !StringUtils.hasText(value.shopId())) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "探店动态必须选择分区和商户");
        }
        Long sectionId = parsePositive(value.sectionId(), "sectionId");
        ContentSection section = sections.selectById(sectionId);
        if (section == null || !Integer.valueOf(1).equals(section.getStatus())) {
            throw BusinessException.notFound("SECTION_NOT_FOUND", "分区不存在或已停用");
        }
        if (!Integer.valueOf(1).equals(section.getAllowShopVisit())) {
            throw BusinessException.badRequest("SECTION_NOT_ALLOWED_FOR_SHOP_VISIT", "该分区不允许发布探店动态");
        }
        PostPlacementSnapshot placement = placement(true, null, value.shopId(), value, context);
        return new PostUpdateTransaction.Placement(sectionId, 1, parsePositive(placement.shopId(), "shopId"),
                placement.cityCode(), placement.districtCode(), placement.locationLabel());
    }

    private PostPlacementSnapshot placement(boolean shopVisit, String userCityCode, String shopId,
            PostUpdateDTO value, Context context) {
        try {
            return merchant.placement(shopVisit, userCityCode, shopId, value.longitude(), value.latitude(),
                    value.locationLabel(), context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            String message = reviewedMessage(exception);
            if (exception.status() == 400) throw BusinessException.badRequest(code, message);
            if (exception.status() == 404) throw BusinessException.notFound(code, message);
            if (exception.status() == 500 && Set.of("DEFAULT_CITY_MISSING", "SHOP_CITY_INVALID",
                    "SHOP_DISTRICT_INVALID", "LOCATION_CITY_CONFIGURATION_INVALID").contains(code)) {
                throw new BusinessException(500, code, message);
            }
            log.warn("[动态更新] merchant位置调用失败，status={}", exception.status());
            throw new BusinessException(503, "SHOP_SERVICE_UNAVAILABLE", "门店服务暂不可用");
        }
    }

    private PostMediaBindingSnapshot prepare(Long postId, Long userId, List<Long> target,
            String operationId, String eventId) {
        var command = new PostMediaBindingCommand(postId.toString(), userId.toString(),
                target.stream().map(String::valueOf).toList(), operationId);
        return requireMedia(mediaGateway.prepare("post-prepare-" + eventId, command), postId, target);
    }

    private PostMediaBindingSnapshot commit(Long postId, List<Long> target,
            String operationId, String eventId) {
        var result = requireMedia(mediaGateway.commit("post-commit-" + eventId,
                new PostMediaOperationCommand(postId.toString(), operationId)), postId, target);
        if (!"COMMITTED".equals(result.state())) {
            throw new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "动态媒体服务暂不可用");
        }
        return result;
    }

    private PostMediaBindingSnapshot requireMedia(PostMediaBindingSnapshot snapshot,
            Long postId, List<Long> expected) {
        if (snapshot == null || !postId.toString().equals(snapshot.postId())
                || snapshot.operationId() == null || snapshot.state() == null
                || !snapshot.media().stream().map(value -> value.id()).toList()
                        .equals(expected.stream().map(String::valueOf).toList())) {
            throw new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "动态媒体服务暂不可用");
        }
        return snapshot;
    }

    private boolean matches(ContentPost post, PostUpdateTransaction.Placement placement,
            String title, String content, List<Long> target) {
        return Objects.equals(post.getSectionId(), placement.sectionId())
                && Objects.equals(post.getShopVisit(), placement.shopVisit())
                && Objects.equals(post.getShopId(), placement.shopId())
                && Objects.equals(post.getCityCode(), placement.cityCode())
                && Objects.equals(post.getDistrictCode(), placement.districtCode())
                && Objects.equals(post.getLocationLabel(), placement.locationLabel())
                && Objects.equals(post.getTitle(), title)
                && Objects.equals(post.getContent(), content)
                && relationIds(post.getId()).equals(target);
    }

    private List<Long> relationIds(Long postId) {
        return postMedia.selectList(new QueryWrapper<PostMedia>().eq("post_id", postId)
                        .orderByAsc("sort", "id"))
                .stream().map(PostMedia::getMediaAssetId).toList();
    }

    private List<Long> parseMediaIds(List<String> values) {
        List<Long> ids = values.stream().map(value -> parsePositive(value, "mediaIds")).toList();
        if (ids.size() > 9 || new HashSet<>(ids).size() != ids.size()) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "mediaIds最多9个且不能重复");
        }
        return ids;
    }

    private Long parsePositive(String value, String field) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new NumberFormatException("non-positive");
            return parsed;
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ID", field + "必须是正整数字符串");
        }
    }

    private String normalizeTitle(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String operationId(Long postId, List<Long> mediaIds) {
        String ids = mediaIds.stream().map(String::valueOf).reduce((left, right) -> left + "," + right).orElse("");
        return "post:" + postId + ":" + sha256(ids).substring(0, 32);
    }

    private String requestFingerprint(PostUpdateTransaction.Placement placement,
            String title, String content, List<Long> mediaIds) {
        String ids = mediaIds.stream().map(String::valueOf).reduce((left, right) -> left + "," + right).orElse("");
        return sha256(String.join("\u001f", String.valueOf(placement.sectionId()),
                String.valueOf(placement.shopVisit()), String.valueOf(placement.shopId()),
                String.valueOf(placement.cityCode()), String.valueOf(placement.districtCode()),
                String.valueOf(placement.locationLabel()), String.valueOf(title), content, ids));
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256不可用", exception);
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

    private String reviewedMessage(FeignException exception) {
        try {
            String value = json.readTree(exception.contentUTF8()).path("message").asString();
            return value.isBlank() ? "请求参数错误" : value;
        } catch (RuntimeException ignored) { return "请求参数错误"; }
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
