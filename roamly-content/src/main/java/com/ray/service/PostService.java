package com.ray.service;

/** 维护动态主体及其作者权限。 */
public interface PostService {
    /** 逻辑删除当前消费者发布的可见动态，并保留历史互动与媒体关系。 */
    void delete(Long postId);
}
