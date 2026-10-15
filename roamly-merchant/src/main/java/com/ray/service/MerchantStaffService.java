package com.ray.service;

import com.ray.dto.MerchantStaffAcceptanceDTO;
import com.ray.dto.MerchantStaffInvitationCreateDTO;
import com.ray.result.PageResult;
import com.ray.vo.MerchantStaffInvitationVO;
import com.ray.vo.MerchantStaffVO;

/** 提供租户员工查询、短时邀请和员工状态管理能力。 */
public interface MerchantStaffService {
    PageResult<MerchantStaffVO> list(int page, int size);

    MerchantStaffInvitationVO invite(MerchantStaffInvitationCreateDTO request, String idempotencyKey);

    MerchantStaffInvitationVO revoke(Long id, String idempotencyKey);

    MerchantStaffVO accept(MerchantStaffAcceptanceDTO request, String idempotencyKey);

    MerchantStaffVO setEnabled(Long id, boolean enabled, String idempotencyKey);
}
