package com.roamly.merchant.config;

import cn.dev33.satoken.stp.StpLogic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Merchant endpoints use their own Sa-Token login type. */
@Configuration
public class AdminSaTokenConfiguration {
    @Bean("merchantStpLogic")
    StpLogic merchantStpLogic() {
        return new StpLogic("merchant");
    }
}
