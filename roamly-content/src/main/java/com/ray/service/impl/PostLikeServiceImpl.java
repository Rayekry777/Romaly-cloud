package com.ray.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ray.entity.ContentPost;
import com.ray.entity.PostLike;
import com.ray.exception.BusinessException;
import com.ray.mapper.ContentPostMapper;
import com.ray.mapper.PostLikeMapper;
import com.ray.result.PageResult;
import com.ray.service.PostLikeService;
import com.ray.vo.UserVO;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.content.ContentConsumerAuthority;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Keeps identity calls outside short local transactions and treats content tables as interaction authority. */
@Service
public class PostLikeServiceImpl implements PostLikeService {
    private final ContentPostMapper posts;
    private final PostLikeMapper likes;
    private final ContentConsumerAuthority authority;
    private final TransactionTemplate transactions;

    public PostLikeServiceImpl(ContentPostMapper posts, PostLikeMapper likes,
            ContentConsumerAuthority authority, TransactionTemplate transactions) {
        this.posts = posts;
        this.likes = likes;
        this.authority = authority;
        this.transactions = transactions;
    }

    /** The unique relation key prevents duplicate requests from increasing the count twice. */
    @Override
    public void like(Long postId) {
        requireVisible(postId);
        Long userId = Long.valueOf(authority.require().id());
        transactions.executeWithoutResult(status -> {
            if (likes.insertIgnore(postId, userId) == 0) return;
            if (posts.incrementLikedCount(postId) != 1) {
                throw new BusinessException(409, "POST_STATUS_CONFLICT", "动态状态已变化，请重试");
            }
        });
    }

    /** A missing relation remains a successful no-op and cannot decrement the counter again. */
    @Override
    public void unlike(Long postId) {
        requireVisible(postId);
        Long userId = Long.valueOf(authority.require().id());
        transactions.executeWithoutResult(status -> {
            int deleted = likes.delete(new QueryWrapper<PostLike>()
                    .eq("post_id", postId).eq("user_id", userId));
            if (deleted == 0) return;
            if (posts.decrementLikedCount(postId) != 1) {
                throw new BusinessException(409, "POST_STATUS_CONFLICT", "动态状态已变化，请重试");
            }
        });
    }

    /** Validates a supplied session and resolves only the identity-owned fields required by the response. */
    @Override
    public PageResult<UserVO> list(Long postId, int page, int size) {
        authority.optional();
        requireVisible(postId);
        long total = likes.selectCount(new QueryWrapper<PostLike>().eq("post_id", postId));
        long offset = (long) (page - 1) * size;
        List<UserVO> items = likes.selectLikePage(postId, offset, size).stream().map(this::view).toList();
        return new PageResult<>(items, page, size, total);
    }

    private ContentPost requireVisible(Long postId) {
        ContentPost post = posts.selectById(postId);
        if (post == null || !Integer.valueOf(0).equals(post.getStatus())) {
            throw BusinessException.notFound("POST_NOT_FOUND", "动态不存在或已不可见");
        }
        return post;
    }

    private UserVO view(PostLike like) {
        try {
            ConsumerSummary summary = authority.summary(like.getUserId());
            return new UserVO(summary.id(), summary.nickName(), summary.icon());
        } catch (BusinessException exception) {
            if (exception.status() == 404 && "USER_NOT_FOUND".equals(exception.code())) {
                return new UserVO(like.getUserId().toString(), "已注销用户", "");
            }
            throw exception;
        }
    }
}
