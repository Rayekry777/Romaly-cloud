package com.roamly.trade.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/** 备注更新保留商户经营门禁先于ID及JSON校验，核销员沿用本店核销资格。 */
public class RedemptionNoteAccessInterceptor implements HandlerInterceptor {
    private final TradeAuthorityGateway authorities;

    public RedemptionNoteAccessInterceptor(TradeAuthorityGateway authorities) { this.authorities = authorities; }

    /** 仅对已迁移的备注PUT检查本次请求权威身份。 */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("PUT".equals(request.getMethod())) authorities.requireMerchantRedemptionReader();
        return true;
    }
}
