package com.ray.service;

import com.ray.vo.PostDetailVO;

/** 维护动态主体及其作者权限。 */
public interface PostService {
    /** 查询一条可见动态，并组装权威作者、媒体、门店和当前用户状态。 */
    PostDetailVO get(Long postId);

    /** 逻辑删除当前消费者发布的可见动态，并保留历史互动与媒体关系。 */
    void delete(Long postId);
}
