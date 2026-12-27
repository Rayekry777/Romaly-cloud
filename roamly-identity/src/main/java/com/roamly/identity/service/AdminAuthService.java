package com.roamly.identity.service;

import com.roamly.identity.dto.AdminLoginDTO;
import com.roamly.identity.dto.AdminPasswordChangeDTO;
import com.roamly.identity.vo.AdminAuthTokenVO;
import com.roamly.identity.vo.CurrentAdminVO;

/** 管理员登录域服务。 */
public interface AdminAuthService {
    /** 仅在服务端消费受信换票记录后创建本环境的管理会话。 */
    AdminAuthTokenVO exchangeVerifiedTicket(long adminId);

    /** 校验用户名密码并创建独立管理员会话。 */
    AdminAuthTokenVO login(AdminLoginDTO request, String clientAddress);
    /** 返回当前启用管理员摘要。 */
    CurrentAdminVO currentAdmin();
    /** 注销当前管理员会话。 */
    void logout();
    /** 修改本人密码并注销全部旧会话。 */
    void changePassword(AdminPasswordChangeDTO request);
    /** 权威校验账号状态，限制强制改密账号只能访问本人认证操作。 */
    void assertRequestAllowed(String method, String path);
    /** 校验当前启用管理员是否持有指定固定权限。 */
    void requirePermission(String permission);

    /** 返回当前管理员 ID，要求当前会话有效。 */
    Long currentAdminId();

    /** 按管理员 ID 重新读取权威账号状态和固定权限。 */
    CurrentAdminVO currentAdminById(Long adminId);

    /** 使指定管理员的全部会话失效。 */
    void invalidateAllSessions(Long adminId);
}
