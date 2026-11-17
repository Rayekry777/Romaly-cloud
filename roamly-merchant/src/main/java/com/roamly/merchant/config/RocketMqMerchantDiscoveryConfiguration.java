package com.roamly.merchant.config;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 创建与商户实时通知账号隔离的门店发现事件生产者。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ray.discovery.events.enabled", havingValue = "true")
public class RocketMqMerchantDiscoveryConfiguration {
    /** 使用只允许发布领域Topic的独立发现生产身份。 */
    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer merchantDiscoveryProducer(
            @Value("${ray.discovery.events.namesrv-addr}") String namesrv,
            @Value("${ray.discovery.events.access-key}") String accessKey,
            @Value("${ray.discovery.events.secret-key}") String secretKey) {
        validate(namesrv, accessKey, secretKey);
        DefaultMQProducer producer = new DefaultMQProducer("roamly-merchant-discovery",
                new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        producer.setNamesrvAddr(namesrv);
        producer.setInstanceName("roamly-merchant-discovery");
        producer.setVipChannelEnabled(false);
        producer.setRetryTimesWhenSendFailed(0);
        producer.setSendMsgTimeout(3000);
        try {
            producer.start();
            return producer;
        } catch (Exception exception) {
            producer.shutdown();
            throw new IllegalStateException("RocketMQ merchant discovery producer startup failed", exception);
        }
    }

    private void validate(String namesrv, String accessKey, String secretKey) {
        if (namesrv == null || !namesrv.matches(
                "[A-Za-z0-9._-]+:[1-9][0-9]{0,4}(?:;[A-Za-z0-9._-]+:[1-9][0-9]{0,4})*")) {
            throw new IllegalArgumentException("Merchant discovery RocketMQ nameserver is invalid");
        }
        if (accessKey == null || !accessKey.matches("[A-Za-z0-9._:-]{4,128}")
                || secretKey == null || !secretKey.matches("[\\x21-\\x7E]{8,256}")) {
            throw new IllegalArgumentException("Merchant discovery RocketMQ credentials are required");
        }
    }
}
