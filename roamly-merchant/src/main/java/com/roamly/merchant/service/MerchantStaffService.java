package com.roamly.merchant.service;

import com.roamly.merchant.dto.MerchantStaffAcceptanceDTO;
import com.roamly.merchant.dto.MerchantStaffInvitationCreateDTO;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.vo.MerchantStaffInvitationVO;
import com.roamly.merchant.vo.MerchantStaffVO;

/** 提供租户员工查询、短时邀请和员工状态管理能力。 */
public interface MerchantStaffService {
    PageResult<MerchantStaffVO> list(int page, int size);

    MerchantStaffInvitationVO invite(MerchantStaffInvitationCreateDTO request, String idempotencyKey);

    MerchantStaffInvitationVO revoke(Long id, String idempotencyKey);

    MerchantStaffVO accept(MerchantStaffAcceptanceDTO request, String idempotencyKey);

    MerchantStaffVO setEnabled(Long id, boolean enabled, String idempotencyKey);
}
