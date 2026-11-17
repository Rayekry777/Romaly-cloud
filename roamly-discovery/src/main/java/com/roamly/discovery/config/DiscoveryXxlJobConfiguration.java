package com.roamly.discovery.config;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Starts the discovery executor only when deployment explicitly enables it. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "ray.job", name = "enabled", havingValue = "true")
public class DiscoveryXxlJobConfiguration {
    @Bean
    XxlJobSpringExecutor discoveryXxlJobExecutor(DiscoveryXxlJobProperties properties) {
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
