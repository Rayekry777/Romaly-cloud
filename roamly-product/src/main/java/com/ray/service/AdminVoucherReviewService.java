package com.ray.service;

import com.ray.dto.PlatformSubsidyUpdateDTO;

/** 平台团购券审核与补贴治理能力。 */
public interface AdminVoucherReviewService {
    /** 设置平台自担补贴，校验商品版本与合计优惠，不改写历史订单。 */
    void updatePlatformSubsidy(Long productId, PlatformSubsidyUpdateDTO request);
}
