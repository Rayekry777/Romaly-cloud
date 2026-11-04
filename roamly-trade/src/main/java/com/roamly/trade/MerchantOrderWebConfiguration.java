package com.roamly.trade;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 仅为已迁移的商户订单、核销读取和管理核销GET安装原前置门禁。 */
@Configuration
public class MerchantOrderWebConfiguration implements WebMvcConfigurer {
    private final TradeAuthorityGateway gateway;
    private final TradeAdminAuthorityService admins;
    // MVC配置初始化不能提前创建Feign客户端，否则其MVC契约解析会反向依赖当前配置。
    public MerchantOrderWebConfiguration(@Lazy TradeAuthorityGateway gateway, @Lazy TradeAdminAuthorityService admins) {
        this.gateway = gateway;
        this.admins = admins;
    }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new MerchantOrderAccessInterceptor(gateway)).addPathPatterns("/v1/merchant/orders");
        registry.addInterceptor(new MerchantRedemptionAccessInterceptor(gateway))
                .addPathPatterns("/v1/merchant/redemptions","/v1/merchant/redemptions/*",
                        "/v1/merchant/redemptions/*/income-breakdown");
        registry.addInterceptor(new RedemptionAdminAccessInterceptor(admins))
                .addPathPatterns("/v1/admin/redemptions", "/v1/admin/redemptions/*");
    }
}
