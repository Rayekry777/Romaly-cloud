package com.ray.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ray.entity.ContentPost;
import com.ray.entity.PostMedia;
import com.ray.exception.BusinessException;
import com.ray.mapper.ContentPostMapper;
import com.ray.mapper.PostMediaMapper;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 在content单库短事务内完整替换动态和媒体ID关系并追加Outbox。 */
@Service
public class PostUpdateTransaction {
    private final ContentPostMapper posts;
    private final PostMediaMapper relations;
    private final PostMediaChangeStore changes;

    public PostUpdateTransaction(ContentPostMapper posts, PostMediaMapper relations,
            PostMediaChangeStore changes) {
        this.posts = posts;
        this.relations = relations;
        this.changes = changes;
    }

    /** 锁定动态后校验作者和状态，完整替换可编辑事实。 */
    @Transactional
    public ContentPost update(Long postId, Long userId, Placement placement, String title,
            String content, List<Long> mediaIds, String operationId, String requestFingerprint,
            String eventId, String traceId) {
        ContentPost current = posts.selectOne(new QueryWrapper<ContentPost>()
                .eq("id", postId).eq("status", 0).last("FOR UPDATE"));
        if (current == null) throw BusinessException.notFound("POST_NOT_FOUND", "动态不存在或不可见");
        if (!userId.equals(current.getUserId())) {
            throw new BusinessException(403, "FORBIDDEN", "只有作者可以修改或删除动态");
        }
        if (posts.updateVisiblePost(postId, placement.sectionId(), placement.shopVisit(),
                placement.shopId(), placement.cityCode(), placement.districtCode(),
                placement.locationLabel(), title, content) != 1) {
            throw new BusinessException(409, "POST_STATUS_CONFLICT", "动态状态已变化，请重试");
        }
        relations.delete(new QueryWrapper<PostMedia>().eq("post_id", postId));
        for (int index = 0; index < mediaIds.size(); index++) {
            PostMedia relation = new PostMedia();
            relation.setPostId(postId);
            relation.setMediaAssetId(mediaIds.get(index));
            relation.setSort(index);
            if (relations.insert(relation) != 1) throw new IllegalStateException("动态媒体关系写入失败");
        }
        changes.append(eventId, postId, userId, operationId, requestFingerprint, mediaIds, traceId);
        return posts.selectById(postId);
    }

    /** 已解析且可直接写入content事实的位置值。 */
    public record Placement(Long sectionId, int shopVisit, Long shopId, String cityCode,
            String districtCode, String locationLabel) {}
}
