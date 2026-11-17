package com.roamly.content.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.roamly.content.entity.Follow;
import com.roamly.content.mapper.FollowMapper;
import com.roamly.content.service.FollowService;
import com.roamly.content.vo.UserVO;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.content.security.ContentConsumerAuthority;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Keeps remote identity calls outside the short local relation transaction. */
@Service
public class FollowServiceImpl implements FollowService {
    private final FollowMapper follows;
    private final ContentConsumerAuthority authority;
    private final TransactionTemplate transactions;

    public FollowServiceImpl(FollowMapper follows, ContentConsumerAuthority authority,
            TransactionTemplate transactions) {
        this.follows = follows;
        this.authority = authority;
        this.transactions = transactions;
    }

    /** The unique relation key preserves the monolith's idempotent final state under concurrency. */
    @Override
    public void follow(Long targetUserId) {
        Long userId = currentUserId();
        transactions.executeWithoutResult(status -> {
            if (exists(userId, targetUserId)) return;
            Follow relation = new Follow();
            relation.setUserId(userId);
            relation.setFollowUserId(targetUserId);
            try { follows.insert(relation); }
            catch (DuplicateKeyException ignored) { /* Concurrent calls converge on one relation. */ }
        });
    }

    @Override
    public void unfollow(Long targetUserId) {
        Long userId = currentUserId();
        transactions.executeWithoutResult(status -> follows.delete(new QueryWrapper<Follow>()
                .eq("user_id", userId).eq("follow_user_id", targetUserId)));
    }

    @Override
    public boolean isFollowing(Long targetUserId) {
        return exists(currentUserId(), targetUserId);
    }

    /** Resolves only intersected IDs through identity and never reads another service database. */
    @Override
    public List<UserVO> listCommonFollowing(Long otherUserId) {
        Long currentUserId = currentUserId();
        return follows.selectCommonFollowing(currentUserId, otherUserId).stream()
                .map(authority::summary)
                .map(this::view)
                .toList();
    }

    private Long currentUserId() {
        return Long.valueOf(authority.require().id());
    }

    private boolean exists(Long userId, Long targetUserId) {
        return follows.selectCount(new QueryWrapper<Follow>()
                .eq("user_id", userId).eq("follow_user_id", targetUserId)) > 0;
    }

    private UserVO view(ConsumerSummary summary) {
        return new UserVO(summary.id(), summary.nickName(), summary.icon());
    }
}
