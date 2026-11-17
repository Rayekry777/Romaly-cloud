package com.roamly.identity.config;

import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Creates the identity audit producer only when the committed RocketMQ transport is explicitly selected. */
@Configuration
@ConditionalOnProperty(name = "ray.audit.transport", havingValue = "rocketmq")
public class RocketMqIdentityConfiguration {
    /** Starts one role-scoped producer; audit failures remain Outbox retries outside business requests. */
    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer identityAuditProducer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.access-key}") String accessKey,
            @Value("${ray.rocketmq.secret-key}") String secretKey) {
        DefaultMQProducer producer = new DefaultMQProducer("roamly-identity-audit",
                new org.apache.rocketmq.acl.common.AclClientRPCHook(
                        new org.apache.rocketmq.acl.common.SessionCredentials(accessKey, secretKey)));
        producer.setNamesrvAddr(namesrv);
        producer.setInstanceName("roamly-identity-audit");
        producer.setVipChannelEnabled(false);
        producer.setRetryTimesWhenSendFailed(0);
        producer.setSendMsgTimeout(3000);
        try {
            producer.start();
            return producer;
        } catch (Exception exception) {
            producer.shutdown();
            throw new IllegalStateException("RocketMQ identity audit producer startup failed", exception);
        }
    }
}
