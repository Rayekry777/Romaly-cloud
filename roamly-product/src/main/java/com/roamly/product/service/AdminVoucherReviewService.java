package com.roamly.product.service;

import com.roamly.product.dto.PlatformSubsidyUpdateDTO;
import com.roamly.product.dto.VoucherReviewApprovalDTO;
import com.roamly.product.dto.VoucherReviewRejectionDTO;
import com.roamly.product.enums.VoucherProductType;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.result.PageResult;
import com.roamly.product.vo.AdminVoucherReviewDetailVO;
import com.roamly.product.vo.AdminVoucherReviewListItemVO;
import com.roamly.product.vo.AdminVoucherReviewResultVO;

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

    /** 以业务幂等键审核通过待审商品，保持单体状态与版本语义。 */
    AdminVoucherReviewResultVO approve(
            Long productId, String idempotencyKey, VoucherReviewApprovalDTO request);

    /** 以业务幂等键驳回待审商品，并保存规范化后的原因。 */
    AdminVoucherReviewResultVO reject(
            Long productId, String idempotencyKey, VoucherReviewRejectionDTO request);
}
