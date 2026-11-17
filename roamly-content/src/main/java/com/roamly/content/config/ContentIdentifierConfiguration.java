package com.roamly.content.config;

import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 为远程媒体准备前需要分配ID的content聚合提供全局Long生成器。 */
@Configuration(proxyBeanMethods = false)
public class ContentIdentifierConfiguration {
    /** 复用MyBatis-Plus默认雪花生成器，并允许部署方覆盖。 */
    @Bean
    @ConditionalOnMissingBean(IdentifierGenerator.class)
    public IdentifierGenerator contentIdentifierGenerator() {
        return DefaultIdentifierGenerator.getInstance();
    }
}
