package com.ray.service;

import com.ray.dto.AdminLoginDTO;
import com.ray.dto.AdminPasswordChangeDTO;
import com.ray.vo.AdminAuthTokenVO;
import com.ray.vo.CurrentAdminVO;

/** 管理员登录域服务。 */
public interface AdminAuthService {
    /** 校验用户名密码并创建独立管理员会话。 */
    AdminAuthTokenVO login(AdminLoginDTO request, String clientAddress);
    /** 返回当前启用管理员摘要。 */
    CurrentAdminVO currentAdmin();
    /** 注销当前管理员会话。 */
    void logout();
    /** 修改本人密码并注销全部旧会话。 */
    void changePassword(AdminPasswordChangeDTO request);
}
