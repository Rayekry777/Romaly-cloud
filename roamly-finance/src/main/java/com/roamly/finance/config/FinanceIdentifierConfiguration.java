package com.roamly.finance.config;

import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 为支付和账本追加事实提供全局Long生成器。 */
@Configuration(proxyBeanMethods = false)
public class FinanceIdentifierConfiguration {
    /** 复用MyBatis-Plus默认雪花生成器，并允许部署方覆盖。 */
    @Bean
    @ConditionalOnMissingBean(IdentifierGenerator.class)
    public IdentifierGenerator financeIdentifierGenerator() {
        return DefaultIdentifierGenerator.getInstance();
    }
}
