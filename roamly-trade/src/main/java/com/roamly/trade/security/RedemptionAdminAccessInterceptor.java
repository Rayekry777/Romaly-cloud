package com.roamly.trade.security;

import com.roamly.trade.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/** 管理核销先验证会话及改密门禁，具体交易权限仍在参数绑定后的Service再次验证。 */
public class RedemptionAdminAccessInterceptor implements HandlerInterceptor {
    private final TradeAdminAuthorityService admins;

    public RedemptionAdminAccessInterceptor(TradeAdminAuthorityService admins) { this.admins = admins; }

    /** 只有角色权限拒绝延后处理，保持单体登录、参数校验、具体权限的异常顺序。 */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!"GET".equals(request.getMethod())) return true;
        try {
            admins.current();
        } catch (BusinessException exception) {
            // identity只有完成当前会话、账号状态和改密校验后才返回该角色拒绝码。
            if (exception.status() != 403 || !"ADMIN_FORBIDDEN".equals(exception.code())) throw exception;
        }
        return true;
    }
}
