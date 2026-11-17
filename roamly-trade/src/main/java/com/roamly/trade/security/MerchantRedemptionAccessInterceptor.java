package com.roamly.trade.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/** 核销读取门禁先于ID绑定；同次请求复用自身核销资格，不能复用订单资格缓存。 */
public class MerchantRedemptionAccessInterceptor implements HandlerInterceptor {
    private final TradeAuthorityGateway gateway;
    public MerchantRedemptionAccessInterceptor(TradeAuthorityGateway gateway) { this.gateway = gateway; }
    /** 仅对已迁移的核销查询GET预先验证原经营状态门禁。 */
    @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) {
        if ("GET".equals(request.getMethod())) gateway.requireMerchantRedemptionReader();
        return true;
    }
}
