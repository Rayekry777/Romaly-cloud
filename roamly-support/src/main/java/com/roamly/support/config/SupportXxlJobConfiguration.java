package com.roamly.support.config;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 仅在部署显式启用时启动support内网XXL-JOB执行器。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class SupportXxlJobConfiguration {
    /** 创建与调度中心共享令牌的support执行器。 */
    @Bean
    public XxlJobSpringExecutor supportXxlJobExecutor(
            SupportXxlJobProperties properties) {
        properties.validate();
        var executor = new XxlJobSpringExecutor();
        executor.setAdminAddresses(properties.getAdminAddresses());
        executor.setAccessToken(properties.getAccessToken());
        executor.setAppname(properties.getAppName());
        executor.setAddress(properties.getAddress());
        executor.setIp(properties.getIp());
        executor.setPort(properties.getPort());
        executor.setLogPath(properties.getLogPath());
        executor.setLogRetentionDays(properties.getLogRetentionDays());
        return executor;
    }
}
