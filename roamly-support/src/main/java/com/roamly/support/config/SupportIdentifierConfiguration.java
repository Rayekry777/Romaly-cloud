package com.roamly.support.config;

import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 为客服消息已读游标等自有事实提供全局Long生成器。 */
@Configuration(proxyBeanMethods = false)
public class SupportIdentifierConfiguration {
    @Bean
    @ConditionalOnMissingBean(IdentifierGenerator.class)
    public IdentifierGenerator supportIdentifierGenerator() {
        return DefaultIdentifierGenerator.getInstance();
    }
}
