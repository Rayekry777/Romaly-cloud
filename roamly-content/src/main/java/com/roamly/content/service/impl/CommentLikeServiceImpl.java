package com.roamly.content.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.content.entity.PostComment;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.PostCommentLikeMapper;
import com.roamly.content.mapper.PostCommentMapper;
import com.roamly.content.service.CommentLikeService;
import com.roamly.content.security.ContentConsumerAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Resolves identity before locking one content-owned comment in a short local transaction. */
@Service
public class CommentLikeServiceImpl implements CommentLikeService {
    private static final int NORMAL = 0;
    private static final int HIDDEN = 2;
    private final PostCommentMapper comments;
    private final PostCommentLikeMapper likes;
    private final ContentConsumerAuthority authority;
    private final TransactionTemplate transactions;

    public CommentLikeServiceImpl(PostCommentMapper comments, PostCommentLikeMapper likes,
            ContentConsumerAuthority authority, TransactionTemplate transactions) {
        this.comments = comments;
        this.likes = likes;
        this.authority = authority;
        this.transactions = transactions;
    }

    /** Only a newly inserted fact increments the redundant counter. */
    @Override
    public void like(Long commentId) {
        Long userId = Long.valueOf(authority.require().id());
        transactions.executeWithoutResult(status -> {
            PostComment comment = requireLocked(commentId);
            requireNormal(comment, "评论不可点赞");
            if (likes.insertIgnore(commentId, userId) == 0) return;
            if (comments.incrementLikedCount(commentId) != 1) {
                throw new BusinessException(500, "COMMENT_COUNTER_FAILED", "评论计数更新失败");
            }
        });
    }

    /** Only a removed fact decrements the redundant counter. */
    @Override
    public void unlike(Long commentId) {
        Long userId = Long.valueOf(authority.require().id());
        transactions.executeWithoutResult(status -> {
            PostComment comment = requireLocked(commentId);
            requireNormal(comment, "评论不可取消点赞");
            if (likes.deleteByCommentAndUser(commentId, userId) == 0) return;
            if (comments.decrementLikedCount(commentId) != 1) {
                throw new BusinessException(500, "COMMENT_COUNTER_FAILED", "评论计数更新失败");
            }
        });
    }

    private PostComment requireLocked(Long commentId) {
        PostComment comment = comments.selectOne(new QueryWrapper<PostComment>()
                .eq("id", commentId).last("FOR UPDATE"));
        if (comment == null || Integer.valueOf(HIDDEN).equals(comment.getStatus())) {
            throw BusinessException.notFound("COMMENT_NOT_FOUND", "评论不存在或不可见");
        }
        return comment;
    }

    private void requireNormal(PostComment comment, String message) {
        if (!Integer.valueOf(NORMAL).equals(comment.getStatus())) {
            throw new BusinessException(409, "COMMENT_STATUS_CONFLICT", message);
        }
    }
}
