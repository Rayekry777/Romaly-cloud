package com.roamly.merchant.config;

import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 为需要在远程准备前预分配ID的merchant聚合提供MyBatis-Plus雪花ID生成器。 */
@Configuration(proxyBeanMethods = false)
public class MerchantIdentifierConfiguration {
    /** 复用MyBatis-Plus默认生成器，并允许部署方提供显式实现覆盖。 */
    @Bean
    @ConditionalOnMissingBean(IdentifierGenerator.class)
    public IdentifierGenerator merchantIdentifierGenerator() {
        return DefaultIdentifierGenerator.getInstance();
    }
}
