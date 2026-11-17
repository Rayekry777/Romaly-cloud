package com.roamly.content.service;

import com.roamly.content.enums.PostFeedSort;
import com.roamly.content.result.CursorPageResult;
import com.roamly.content.result.PageResult;
import com.roamly.content.vo.PostCardVO;

/** 查询分区、用户、门店及推荐流中的动态卡片。 */
public interface PostFeedService {
    /** 按分区、可选城市和稳定排序游标查询可见动态。 */
    CursorPageResult<PostCardVO> listSectionPosts(
            Long sectionId, String cityCode, PostFeedSort sort, Long cursor, int offset, int size);

    /** 查询存在用户的公开正常动态。 */
    PageResult<PostCardVO> listUserPosts(Long userId, int page, int size);

    /** 查询当前消费者自己的正常动态。 */
    PageResult<PostCardVO> listMyPosts(int page, int size);

    /** 按发布时间游标查询活动门店关联的正常探店动态。 */
    CursorPageResult<PostCardVO> listShopPosts(Long shopId, Long cursor, int offset, int size);

    /** 按城市热度和可选真实定位区县软加权查询推荐动态。 */
    CursorPageResult<PostCardVO> listRecommendedFeed(
            String cityCode, Double longitude, Double latitude, Long cursor, int offset, int size);

    /** 按发布时间查询当前消费者关注作者的正常动态。 */
    CursorPageResult<PostCardVO> listFollowingFeed(Long cursor, int offset, int size);
}
