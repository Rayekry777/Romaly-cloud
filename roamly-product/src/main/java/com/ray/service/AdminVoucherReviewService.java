package com.ray.service;

import com.ray.dto.PlatformSubsidyUpdateDTO;
import com.ray.enums.VoucherProductType;
import com.ray.enums.VoucherReviewStatus;
import com.ray.result.PageResult;
import com.ray.vo.AdminVoucherReviewDetailVO;
import com.ray.vo.AdminVoucherReviewListItemVO;

/** 平台团购券审核与补贴治理能力。 */
public interface AdminVoucherReviewService {
    /** 按审核条件分页查询商品，要求实时管理员权限。 */
    PageResult<AdminVoucherReviewListItemVO> list(
            VoucherReviewStatus status, VoucherProductType productType, String shopId,
            String keyword, int page, int size);

    /** 读取平台审核详情与当前商品配置。 */
    AdminVoucherReviewDetailVO get(Long productId);

    /** 设置平台自担补贴，校验商品版本与合计优惠，不改写历史订单。 */
    void updatePlatformSubsidy(Long productId, PlatformSubsidyUpdateDTO request);
}
