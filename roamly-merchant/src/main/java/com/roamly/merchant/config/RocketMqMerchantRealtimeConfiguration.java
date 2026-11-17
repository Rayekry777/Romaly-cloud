package com.roamly.merchant.config;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 仅在显式启用时创建权限受限的商户实时事件生产者。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ray.realtime.transport", havingValue = "rocketmq")
public class RocketMqMerchantRealtimeConfiguration {
    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer merchantRealtimeProducer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.realtime-access-key}") String accessKey,
            @Value("${ray.rocketmq.realtime-secret-key}") String secretKey) {
        DefaultMQProducer producer = new DefaultMQProducer("roamly-merchant-realtime",
            new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        producer.setNamesrvAddr(namesrv);
        producer.setInstanceName("roamly-merchant-realtime");
        producer.setVipChannelEnabled(false);
        producer.setRetryTimesWhenSendFailed(0);
        producer.setSendMsgTimeout(3000);
        try {
            producer.start();
            return producer;
        } catch (Exception exception) {
            producer.shutdown();
            throw new IllegalStateException("RocketMQ merchant realtime producer startup failed", exception);
        }
    }
}
