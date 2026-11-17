package com.roamly.identity.service;

import com.roamly.identity.dto.AdminPasswordResetDTO;
import com.roamly.identity.dto.AdminUserCreateDTO;
import com.roamly.identity.dto.AdminUserUpdateDTO;
import com.roamly.identity.dto.AdminUserVersionDTO;
import com.roamly.identity.vo.AdminUserVO;

/** 管理员账号生命周期治理服务。 */
public interface AdminUserGovernanceService {
    /** 创建需要首次改密的管理员账号。 */
    AdminUserVO create(AdminUserCreateDTO request);
    /** 修改显示名和固定角色。 */
    AdminUserVO update(String adminUserId, AdminUserUpdateDTO request);
    /** 启用管理员账号。 */
    void activate(String adminUserId, AdminUserVersionDTO request);
    /** 停用管理员账号并清理会话。 */
    void disable(String adminUserId, AdminUserVersionDTO request);
    /** 重置密码、要求首次改密并清理会话。 */
    void resetPassword(String adminUserId, AdminPasswordResetDTO request);
}
