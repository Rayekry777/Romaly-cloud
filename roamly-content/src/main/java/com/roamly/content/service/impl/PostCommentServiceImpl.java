package com.roamly.content.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.content.entity.ContentPost;
import com.roamly.content.entity.PostComment;
import com.roamly.content.entity.PostCommentLike;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.ContentPostMapper;
import com.roamly.content.mapper.PostCommentLikeMapper;
import com.roamly.content.mapper.PostCommentMapper;
import com.roamly.content.result.CursorPageResult;
import com.roamly.content.service.PostCommentService;
import com.roamly.content.vo.CommentThreadVO;
import com.roamly.content.vo.CommentVO;
import com.roamly.content.vo.HighlightCommentVO;
import com.roamly.content.vo.UserVO;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.content.security.ContentConsumerAuthority;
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
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Uses content-owned facts for cursor ordering and counters while resolving identity outside transactions. */
@Service
public class PostCommentServiceImpl implements PostCommentService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int NORMAL = 0;
    private static final int DELETED = 1;
    private static final int HIDDEN = 2;
    private final ContentPostMapper posts;
    private final PostCommentMapper comments;
    private final PostCommentLikeMapper likes;
    private final ContentConsumerAuthority authority;
    private final TransactionTemplate transactions;

    public PostCommentServiceImpl(ContentPostMapper posts, PostCommentMapper comments,
            PostCommentLikeMapper likes, ContentConsumerAuthority authority, TransactionTemplate transactions) {
        this.posts = posts;
        this.comments = comments;
        this.likes = likes;
        this.authority = authority;
        this.transactions = transactions;
    }

    /** Validates optional authentication before reading the authoritative post and ordered comment facts. */
    @Override
    public CursorPageResult<CommentThreadVO> listThreads(
            Long postId, String sort, Long cursor, int offset, int size) {
        Long currentUserId = optionalUserId();
        ContentPost post = requireVisiblePost(postId, false);
        validateCursor(cursor, offset);
        String normalizedSort = "LATEST".equalsIgnoreCase(sort) ? "LATEST" : "HOT";
        List<PostComment> fetched = comments.selectRoots(postId, normalizedSort, cursor,
                cursor == null || !"LATEST".equals(normalizedSort) ? null : cursorTime(cursor),
                offset, size + 1);
        boolean hasMore = fetched.size() > size;
        List<PostComment> roots = List.copyOf(fetched.subList(0, Math.min(size, fetched.size())));
        Map<Long, List<PostComment>> replies = loadReplies(roots);
        List<PostComment> replyValues = replies.values().stream().flatMap(List::stream).toList();
        ViewContext context = context(roots, replyValues, List.of(post), currentUserId);
        List<CommentThreadVO> items = roots.stream()
                .map(root -> thread(root, replies.getOrDefault(root.getId(), List.of()), context)).toList();
        if (roots.isEmpty()) return new CursorPageResult<>(List.of(), 0, 0, false);
        long nextCursor = score(roots.getLast(), normalizedSort);
        int same = (int) roots.stream().filter(item -> score(item, normalizedSort) == nextCursor).count();
        int nextOffset = cursor != null && cursor == nextCursor ? offset + same : same;
        return new CursorPageResult<>(items, nextCursor, nextOffset, hasMore);
    }

    /** Commits the new root and post counter before resolving its public author summary. */
    @Override
    public CommentVO createRoot(Long postId, String content) {
        Long userId = requiredUserId();
        Created created = transactions.execute(status -> {
            ContentPost post = requireVisiblePost(postId, true);
            PostComment comment = newComment(postId, userId, content);
            if (comments.insert(comment) != 1 || posts.incrementCommentCount(postId) != 1) {
                throw new BusinessException(500, "COMMENT_CREATE_FAILED", "评论发布失败");
            }
            return new Created(comment, post);
        });
        return view(created.comment(), context(List.of(created.comment()), List.of(),
                List.of(created.post()), userId));
    }

    /** Resolves a reply target to its root and preserves ascending time cursor semantics. */
    @Override
    public CursorPageResult<CommentVO> listReplies(Long commentId, Long cursor, int offset, int size) {
        Long currentUserId = optionalUserId();
        PostComment target = requireComment(commentId, false);
        ContentPost post = requireVisiblePost(target.getPostId(), false);
        validateCursor(cursor, offset);
        Long rootId = target.getRootId() == null ? target.getId() : target.getRootId();
        List<PostComment> fetched = comments.selectReplies(
                rootId, cursor == null ? null : cursorTime(cursor), offset, size + 1);
        boolean hasMore = fetched.size() > size;
        List<PostComment> page = List.copyOf(fetched.subList(0, Math.min(size, fetched.size())));
        ViewContext context = context(List.of(target), page, List.of(post), currentUserId);
        List<CommentVO> items = page.stream().map(item -> view(item, context)).toList();
        if (page.isEmpty()) return new CursorPageResult<>(List.of(), 0, 0, false);
        long nextCursor = createdMillis(page.getLast());
        int same = (int) page.stream().filter(item -> createdMillis(item) == nextCursor).count();
        int nextOffset = cursor != null && cursor == nextCursor ? offset + same : same;
        return new CursorPageResult<>(items, nextCursor, nextOffset, hasMore);
    }

    /** Locks target, root and post locally; identity resolution occurs after commit. */
    @Override
    public CommentVO createReply(Long commentId, String content) {
        Long userId = requiredUserId();
        Created created = transactions.execute(status -> {
            PostComment target = requireComment(commentId, true);
            Long rootId = target.getRootId() == null ? target.getId() : target.getRootId();
            PostComment root = lockedComment(rootId);
            if (root == null || !Integer.valueOf(NORMAL).equals(root.getStatus())) {
                throw new BusinessException(409, "COMMENT_STATUS_CONFLICT", "该讨论已删除或不可回复");
            }
            ContentPost post = requireVisiblePost(target.getPostId(), true);
            PostComment reply = newComment(post.getId(), userId, content);
            reply.setRootId(rootId);
            reply.setParentId(target.getId());
            reply.setReplyToUserId(target.getUserId());
            if (comments.insert(reply) != 1 || comments.incrementReplyCount(rootId) != 1
                    || posts.incrementCommentCount(post.getId()) != 1) {
                throw new BusinessException(500, "COMMENT_REPLY_FAILED", "回复发布失败");
            }
            if (post.getUserId().equals(userId)) comments.markAuthorReplied(rootId);
            return new Created(reply, post);
        });
        return view(created.comment(), context(List.of(created.comment()), List.of(),
                List.of(created.post()), userId));
    }

    /** Applies the monolith's author check and counter changes in one local transaction. */
    @Override
    public void delete(Long commentId) {
        Long userId = requiredUserId();
        transactions.executeWithoutResult(status -> {
            PostComment comment = requireComment(commentId, true);
            if (!userId.equals(comment.getUserId())) {
                throw new BusinessException(403, "FORBIDDEN", "只有评论作者可以删除评论");
            }
            if (Integer.valueOf(DELETED).equals(comment.getStatus())) return;
            if (!Integer.valueOf(NORMAL).equals(comment.getStatus())) {
                throw new BusinessException(409, "COMMENT_STATUS_CONFLICT", "评论状态不允许删除");
            }
            ContentPost post = requireVisiblePost(comment.getPostId(), true);
            if (comments.markDeleted(commentId) != 1 || posts.decrementCommentCount(post.getId()) != 1) {
                throw new BusinessException(409, "COMMENT_STATUS_CONFLICT", "评论状态已发生变化");
            }
            if (comment.getRootId() != null) {
                if (comments.decrementReplyCount(comment.getRootId()) != 1) {
                    throw new BusinessException(500, "COMMENT_COUNTER_FAILED", "评论计数更新失败");
                }
                int authorReplied = comments.countPostAuthorReplies(comment.getRootId()) > 0 ? 1 : 0;
                if (comments.setAuthorReplied(comment.getRootId(), authorReplied) != 1) {
                    throw new BusinessException(500, "COMMENT_COUNTER_FAILED", "评论计数更新失败");
                }
            }
        });
    }

    /** 批量计算热门根评论；列表读取不依赖缓存，也不改变评论事实。 */
    @Override
    public Map<Long, HighlightCommentVO> findHighlights(List<Long> postIds) {
        if (postIds == null || postIds.isEmpty()) return Map.of();
        List<PostComment> values = comments.selectList(new QueryWrapper<PostComment>()
                .in("post_id", postIds).isNull("root_id").eq("status", NORMAL)
                .and(value -> value.ge("liked_count", 3).or().ge("reply_count", 2)
                        .or().eq("author_replied", 1))
                .orderByDesc("liked_count", "reply_count", "author_replied", "create_time", "id"));
        Map<Long, PostComment> selected = new LinkedHashMap<>();
        values.forEach(value -> selected.putIfAbsent(value.getPostId(), value));
        Map<Long, HighlightCommentVO> result = new LinkedHashMap<>();
        selected.forEach((postId, comment) -> result.put(postId, new HighlightCommentVO(
                comment.getId().toString(), summary(comment.getUserId()),
                abbreviate(comment.getContent(), 120), value(comment.getLikedCount()),
                value(comment.getReplyCount()))));
        return Map.copyOf(result);
    }

    private ContentPost requireVisiblePost(Long postId, boolean lock) {
        QueryWrapper<ContentPost> query = new QueryWrapper<ContentPost>()
                .eq("id", postId).eq("status", NORMAL);
        if (lock) query.last("FOR UPDATE");
        ContentPost post = posts.selectOne(query);
        if (post == null) throw BusinessException.notFound("POST_NOT_FOUND", "动态不存在或不可见");
        return post;
    }

    private PostComment requireComment(Long commentId, boolean lock) {
        PostComment comment = lock ? lockedComment(commentId) : comments.selectById(commentId);
        if (comment == null || Integer.valueOf(HIDDEN).equals(comment.getStatus())) {
            throw BusinessException.notFound("COMMENT_NOT_FOUND", "评论不存在或不可见");
        }
        return comment;
    }

    private PostComment lockedComment(Long commentId) {
        return comments.selectOne(new QueryWrapper<PostComment>().eq("id", commentId).last("FOR UPDATE"));
    }

    private void validateCursor(Long cursor, int offset) {
        if (cursor == null && offset != 0) {
            throw BusinessException.badRequest("INVALID_ARGUMENT", "首次请求不能提交 offset");
        }
        if (cursor != null && cursor < 0) throw BusinessException.badRequest("INVALID_ARGUMENT", "cursor 不能为负数");
    }

    private Map<Long, List<PostComment>> loadReplies(List<PostComment> roots) {
        if (roots.isEmpty()) return Map.of();
        return comments.selectRepliesByRoots(roots.stream().map(PostComment::getId).toList()).stream()
                .collect(Collectors.groupingBy(PostComment::getRootId, LinkedHashMap::new, Collectors.toList()));
    }

    private ViewContext context(List<PostComment> roots, List<PostComment> replies,
            List<ContentPost> postValues, Long currentUserId) {
        Set<Long> userIds = new HashSet<>();
        roots.forEach(item -> {
            userIds.add(item.getUserId());
            if (item.getReplyToUserId() != null) userIds.add(item.getReplyToUserId());
        });
        replies.forEach(item -> {
            userIds.add(item.getUserId());
            if (item.getReplyToUserId() != null) userIds.add(item.getReplyToUserId());
        });
        Map<Long, UserVO> users = new HashMap<>();
        userIds.forEach(id -> users.put(id, summary(id)));
        Set<Long> liked = new HashSet<>();
        List<Long> commentIds = new ArrayList<>();
        roots.forEach(item -> commentIds.add(item.getId()));
        replies.forEach(item -> commentIds.add(item.getId()));
        if (currentUserId != null && !commentIds.isEmpty()) {
            likes.selectList(new QueryWrapper<PostCommentLike>().select("comment_id")
                    .eq("user_id", currentUserId).in("comment_id", commentIds))
                    .forEach(item -> liked.add(item.getCommentId()));
        }
        Map<Long, Long> authors = postValues.stream().collect(
                Collectors.toMap(ContentPost::getId, ContentPost::getUserId, (left, right) -> left));
        return new ViewContext(users, liked, authors, currentUserId);
    }

    private UserVO summary(Long userId) {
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

    private CommentThreadVO thread(PostComment root, List<PostComment> replies, ViewContext context) {
        List<PostComment> preview = replies.size() > 2 ? replies.subList(0, 2) : replies;
        long cursor = preview.isEmpty() ? 0 : createdMillis(preview.getLast());
        int same = (int) preview.stream().filter(item -> createdMillis(item) == cursor).count();
        return new CommentThreadVO(view(root, context), preview.stream().map(item -> view(item, context)).toList(),
                value(root.getReplyCount()), replies.size() > 2, cursor, same);
    }

    private CommentVO view(PostComment comment, ViewContext context) {
        boolean deleted = Integer.valueOf(DELETED).equals(comment.getStatus());
        return new CommentVO(comment.getId().toString(),
                (comment.getRootId() == null ? comment.getId() : comment.getRootId()).toString(),
                context.users().get(comment.getUserId()),
                comment.getReplyToUserId() == null ? null : context.users().get(comment.getReplyToUserId()),
                deleted ? null : comment.getContent(), deleted,
                context.postAuthors().getOrDefault(comment.getPostId(), -1L).equals(comment.getUserId()),
                deleted ? 0 : value(comment.getLikedCount()), !deleted && context.liked().contains(comment.getId()),
                !deleted && comment.getUserId().equals(context.currentUserId()), comment.getCreateTime());
    }

    private PostComment newComment(Long postId, Long userId, String content) {
        PostComment comment = new PostComment();
        comment.setPostId(postId); comment.setUserId(userId); comment.setContent(content.trim());
        comment.setLikedCount(0); comment.setReplyCount(0); comment.setAuthorReplied(0);
        comment.setStatus(NORMAL); comment.setCreateTime(LocalDateTime.now(ZONE));
        return comment;
    }

    private Long optionalUserId() {
        ConsumerSummary current = authority.optional();
        return current == null ? null : Long.valueOf(current.id());
    }

    private Long requiredUserId() { return Long.valueOf(authority.require().id()); }
    private long createdMillis(PostComment item) { return item.getCreateTime().atZone(ZONE).toInstant().toEpochMilli(); }
    private long score(PostComment item, String sort) {
        return "LATEST".equals(sort) ? createdMillis(item)
                : item.getCreateTime().atZone(ZONE).toInstant().getEpochSecond() / 3600
                + (long) value(item.getLikedCount()) * 1000
                + (long) value(item.getReplyCount()) * 2000
                + (long) value(item.getAuthorReplied()) * 3000;
    }
    private LocalDateTime cursorTime(Long cursor) { return LocalDateTime.ofInstant(Instant.ofEpochMilli(cursor), ZONE); }
    private int value(Integer value) { return value == null ? 0 : value; }
    private String abbreviate(String content, int limit) {
        if (content == null) return null;
        int count = content.codePointCount(0, content.length());
        return count <= limit ? content : content.substring(0, content.offsetByCodePoints(0, limit)) + "…";
    }
    private record Created(PostComment comment, ContentPost post) {}
    private record ViewContext(Map<Long, UserVO> users, Set<Long> liked,
                               Map<Long, Long> postAuthors, Long currentUserId) {}
}
