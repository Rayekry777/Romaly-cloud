package com.roamly.trade;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 仅为已迁移的商户订单与核销收入GET安装经营前置门禁。 */
@Configuration
public class MerchantOrderWebConfiguration implements WebMvcConfigurer {
    private final TradeAuthorityGateway gateway;
    // MVC配置初始化不能提前创建Feign客户端，否则其MVC契约解析会反向依赖当前配置。
    public MerchantOrderWebConfiguration(@Lazy TradeAuthorityGateway gateway) { this.gateway = gateway; }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new MerchantOrderAccessInterceptor(gateway)).addPathPatterns("/v1/merchant/orders");
        registry.addInterceptor(new MerchantRedemptionAccessInterceptor(gateway))
                .addPathPatterns("/v1/merchant/redemptions/*/income-breakdown");
    }
}
