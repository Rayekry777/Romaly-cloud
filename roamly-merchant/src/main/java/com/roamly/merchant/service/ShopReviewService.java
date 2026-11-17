package com.roamly.merchant.service;

import com.roamly.merchant.dto.ShopReviewCreateDTO;
import com.roamly.merchant.dto.ShopReviewUpdateDTO;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.vo.ShopReviewVO;

/** 消费者点评查询、创建、完整替换和逻辑删除能力。 */
public interface ShopReviewService {
    /** 查询指定活动门店的正常点评。 */
    PageResult<ShopReviewVO> list(Long shopId, int page, int size, String sort);

    /** 创建当前消费者对门店的终身唯一点评。 */
    ShopReviewVO create(Long shopId, ShopReviewCreateDTO request);

    /** 完整替换当前消费者的正常点评。 */
    ShopReviewVO update(Long shopId, ShopReviewUpdateDTO request);

    /** 幂等逻辑删除当前消费者点评。 */
    void delete(Long shopId);
}
