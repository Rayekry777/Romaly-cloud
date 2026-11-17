package com.roamly.trade.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/** 复用单体商户拦截顺序：经营门禁先于Controller分页绑定与校验。 */
public class MerchantOrderAccessInterceptor implements HandlerInterceptor {
    private final TradeAuthorityGateway gateway;
    public MerchantOrderAccessInterceptor(TradeAuthorityGateway gateway) { this.gateway = gateway; }

    /** 同一次请求中的权威回执由gateway缓存，业务Service仍显式要求该权限。 */
    @Override public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("GET".equals(request.getMethod())) gateway.requireMerchantOrderReader();
        return true;
    }
}
