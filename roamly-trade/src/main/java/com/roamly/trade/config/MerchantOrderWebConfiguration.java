package com.roamly.trade.config;

import com.roamly.trade.security.MerchantOrderAccessInterceptor;
import com.roamly.trade.security.MerchantRedemptionAccessInterceptor;
import com.roamly.trade.security.RedemptionAdminAccessInterceptor;
import com.roamly.trade.security.RedemptionNoteAccessInterceptor;
import com.roamly.trade.security.TradeAdminAuthorityService;
import com.roamly.trade.security.TradeAuthorityGateway;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 为已迁移的商户订单、核销GET与备注PUT安装原前置门禁。 */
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
        registry.addInterceptor(new RedemptionNoteAccessInterceptor(gateway))
                .addPathPatterns("/v1/merchant/redemptions/*/note");
    }
}
