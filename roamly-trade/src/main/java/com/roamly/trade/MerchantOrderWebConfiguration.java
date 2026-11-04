package com.roamly.trade;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 仅为已迁移的商户订单GET安装经营前置门禁。 */
@Configuration
public class MerchantOrderWebConfiguration implements WebMvcConfigurer {
    private final TradeAuthorityGateway gateway;
    public MerchantOrderWebConfiguration(TradeAuthorityGateway gateway) { this.gateway = gateway; }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new MerchantOrderAccessInterceptor(gateway)).addPathPatterns("/v1/merchant/orders");
    }
}
