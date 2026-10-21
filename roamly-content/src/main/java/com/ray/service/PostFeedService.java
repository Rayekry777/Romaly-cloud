package com.ray.service;

import com.ray.enums.PostFeedSort;
import com.ray.result.CursorPageResult;
import com.ray.vo.PostCardVO;

/** 查询分区、用户、门店及推荐流中的动态卡片。 */
public interface PostFeedService {
    /** 按分区、可选城市和稳定排序游标查询可见动态。 */
    CursorPageResult<PostCardVO> listSectionPosts(
            Long sectionId, String cityCode, PostFeedSort sort, Long cursor, int offset, int size);
}
