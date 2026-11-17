package com.roamly.content.service;

import com.roamly.content.dto.PostCreateDTO;
import com.roamly.content.dto.PostUpdateDTO;
import com.roamly.content.vo.PostDetailVO;

/** 维护动态主体及其作者权限。 */
public interface PostService {
    /** 发布普通或探店动态，并在返回前确认全部媒体绑定。 */
    Long create(PostCreateDTO request);

    /** 查询一条可见动态，并组装权威作者、媒体、门店和当前用户状态。 */
    PostDetailVO get(Long postId);

    /** 完整替换当前消费者发布的正常动态及媒体顺序。 */
    PostDetailVO update(Long postId, PostUpdateDTO request);

    /** 逻辑删除当前消费者发布的可见动态，并保留历史互动与媒体关系。 */
    void delete(Long postId);
}
