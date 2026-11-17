package com.roamly.platform.config;

import com.roamly.platform.event.PlatformAuditDeadLetterPublisher;
import com.roamly.platform.event.PlatformAuditEventConsumer;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Starts the platform audit consumer only after its broker ACL and database boundary are configured. */
@Configuration
@ConditionalOnProperty(name = "ray.rocketmq.audit-consumer-enabled", havingValue = "true")
public class RocketMqPlatformAuditConfiguration {
    private static final Logger log = LoggerFactory.getLogger(RocketMqPlatformAuditConfiguration.class);
    /** Wraps the dedicated producer so the listener can acknowledge only after SEND_OK. */
    @Bean
    PlatformAuditDeadLetterPublisher platformAuditDeadLetterPublisher(
            org.apache.rocketmq.client.producer.DefaultMQProducer platformDeadLetterProducer) {
        return new PlatformAuditDeadLetterPublisher(platformDeadLetterProducer);
    }

    /** Creates a latest-offset consumer so previously HTTP-delivered facts are not replayed as new facts. */
    @Bean(destroyMethod = "shutdown")
    DefaultMQPushConsumer platformAuditConsumer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.access-key}") String accessKey,
            @Value("${ray.rocketmq.secret-key}") String secretKey,
            PlatformAuditEventConsumer listener) {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer("roamly-platform-audit",
            new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        consumer.setNamesrvAddr(namesrv);
        consumer.setInstanceName("roamly-platform-audit");
        consumer.setVipChannelEnabled(false);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setConsumeThreadMin(1);
        consumer.setConsumeThreadMax(2);
        consumer.setConsumeMessageBatchMaxSize(1);
        consumer.setMaxReconsumeTimes(PlatformAuditEventConsumer.MAX_RECONSUME_TIMES);
        try {
            // Filter by the immutable envelope after delivery so broker-side tag differences cannot drop a valid event.
            consumer.subscribe("roamly-domain-event", "*");
            consumer.registerMessageListener(listener);
            consumer.start();
            log.info("[平台审计] RocketMQ消费者已启动，group={}，topic={}", "roamly-platform-audit", "roamly-domain-event");
            return consumer;
        } catch (Exception exception) {
            consumer.shutdown();
            throw new IllegalStateException("RocketMQ platform audit consumer startup failed", exception);
        }
    }
}
