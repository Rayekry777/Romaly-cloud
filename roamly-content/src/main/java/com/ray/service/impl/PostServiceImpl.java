package com.ray.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ray.entity.ContentPost;
import com.ray.exception.BusinessException;
import com.ray.mapper.ContentPostMapper;
import com.ray.service.PostService;
import com.roamly.content.ContentConsumerAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 在content本地事务内维护动态状态，并在事务外取得权威消费者身份。 */
@Service
public class PostServiceImpl implements PostService {
    private static final int NORMAL = 0;

    private final ContentPostMapper posts;
    private final ContentConsumerAuthority authority;
    private final TransactionTemplate transactions;

    public PostServiceImpl(ContentPostMapper posts, ContentConsumerAuthority authority,
            TransactionTemplate transactions) {
        this.posts = posts;
        this.authority = authority;
        this.transactions = transactions;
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
}
