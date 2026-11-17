package com.roamly.content.transaction;

import com.roamly.content.repository.PostMediaChangeStore;

import com.roamly.content.entity.ContentPost;
import com.roamly.content.entity.PostMedia;
import com.roamly.content.exception.BusinessException;
import com.roamly.content.mapper.ContentPostMapper;
import com.roamly.content.mapper.PostMediaMapper;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在content单库短事务内创建动态、媒体顺序和创建事件。 */
@Service
public class PostCreateTransaction {
    private final ContentPostMapper posts;
    private final PostMediaMapper relations;
    private final PostMediaChangeStore changes;

    public PostCreateTransaction(ContentPostMapper posts, PostMediaMapper relations,
            PostMediaChangeStore changes) {
        this.posts = posts;
        this.relations = relations;
        this.changes = changes;
    }

    /** 使用预分配ID原子保存完整动态事实和PostChanged Outbox。 */
    @Transactional
    public void create(Long postId, Long userId, PostUpdateTransaction.Placement placement,
            String title, String content, List<Long> mediaIds, String operationId,
            String requestFingerprint, String eventId, String traceId) {
        ContentPost post = new ContentPost();
        post.setId(postId);
        post.setUserId(userId);
        post.setSectionId(placement.sectionId());
        post.setShopVisit(placement.shopVisit());
        post.setShopId(placement.shopId());
        post.setCityCode(placement.cityCode());
        post.setDistrictCode(placement.districtCode());
        post.setLocationLabel(placement.locationLabel());
        post.setTitle(title);
        post.setContent(content);
        post.setLikedCount(0);
        post.setCommentCount(0);
        post.setStatus(0);
        if (posts.insert(post) != 1) {
            throw new BusinessException(500, "POST_CREATE_FAILED", "动态发布失败");
        }
        for (int index = 0; index < mediaIds.size(); index++) {
            PostMedia relation = new PostMedia();
            relation.setPostId(postId);
            relation.setMediaAssetId(mediaIds.get(index));
            relation.setSort(index);
            if (relations.insert(relation) != 1) {
                throw new BusinessException(500, "POST_CREATE_FAILED", "动态发布失败");
            }
        }
        changes.appendCreated(eventId, postId, userId, operationId,
                requestFingerprint, mediaIds, traceId);
    }
}
