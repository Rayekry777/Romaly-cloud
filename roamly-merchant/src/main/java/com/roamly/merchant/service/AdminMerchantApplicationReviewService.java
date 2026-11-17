package com.roamly.merchant.service;

import com.roamly.merchant.dto.MerchantApplicationApprovalDTO;
import com.roamly.merchant.dto.MerchantApplicationRejectionDTO;
import com.roamly.merchant.vo.MerchantApplicationReviewResultVO;
import com.roamly.api.identity.AdminAuthority;

/** 编排管理端商户申请批准与驳回，并在提交后完成会话失效和审计。 */
public interface AdminMerchantApplicationReviewService {
    /** 幂等批准待审核申请，创建唯一门店并激活租户账号。 */
    MerchantApplicationReviewResultVO approve(AdminAuthority authority,String applicationId,
        String idempotencyKey,MerchantApplicationApprovalDTO request);
    /** 幂等驳回待审核申请并保存规范化原因。 */
    MerchantApplicationReviewResultVO reject(AdminAuthority authority,String applicationId,
        String idempotencyKey,MerchantApplicationRejectionDTO request);
}
