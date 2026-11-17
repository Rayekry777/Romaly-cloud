package com.roamly.product.config;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 仅在显式启用时创建权限受限的商品审计生产者。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ray.audit.transport", havingValue = "rocketmq")
public class RocketMqProductAuditConfiguration {
    /** 启动只允许发布领域事件Topic的product生产者。 */
    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer productAuditProducer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.audit-access-key}") String accessKey,
            @Value("${ray.rocketmq.audit-secret-key}") String secretKey) {
        DefaultMQProducer producer = new DefaultMQProducer("roamly-product-audit",
                new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        producer.setNamesrvAddr(namesrv);
        producer.setInstanceName("roamly-product-audit");
        producer.setVipChannelEnabled(false);
        producer.setRetryTimesWhenSendFailed(0);
        producer.setSendMsgTimeout(3000);
        try {
            producer.start();
            return producer;
        } catch (Exception exception) {
            producer.shutdown();
            throw new IllegalStateException("RocketMQ product audit producer startup failed", exception);
        }
    }
}
