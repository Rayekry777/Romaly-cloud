package com.roamly.platform.config;

import com.roamly.platform.event.PlatformRealtimeDeadLetterPublisher;
import com.roamly.platform.event.PlatformRealtimeEventConsumer;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 使用独立账号和消费组接收实时刷新主题。 */
@Configuration
@ConditionalOnProperty(name = "ray.rocketmq.realtime-consumer-enabled", havingValue = "true")
public class RocketMqPlatformRealtimeConfiguration {
    private static final Logger log = LoggerFactory.getLogger(RocketMqPlatformRealtimeConfiguration.class);

    @Bean
    PlatformRealtimeDeadLetterPublisher platformRealtimeDeadLetterPublisher(
            DefaultMQProducer platformDeadLetterProducer) {
        return new PlatformRealtimeDeadLetterPublisher(platformDeadLetterProducer);
    }

    @Bean(destroyMethod = "shutdown")
    DefaultMQPushConsumer platformRealtimeConsumer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.realtime-access-key}") String accessKey,
            @Value("${ray.rocketmq.realtime-secret-key}") String secretKey,
            PlatformRealtimeEventConsumer listener) {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer("roamly-platform-realtime",
            new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        consumer.setNamesrvAddr(namesrv);
        consumer.setInstanceName("roamly-platform-realtime");
        consumer.setVipChannelEnabled(false);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setConsumeThreadMin(1);
        consumer.setConsumeThreadMax(2);
        consumer.setConsumeMessageBatchMaxSize(1);
        consumer.setMaxReconsumeTimes(PlatformRealtimeEventConsumer.MAX_RECONSUME_TIMES);
        try {
            consumer.subscribe("roamly-realtime-event", "*");
            consumer.registerMessageListener(listener);
            consumer.start();
            log.info("[平台实时事件] RocketMQ消费者已启动，group={}，topic={}",
                "roamly-platform-realtime", "roamly-realtime-event");
            return consumer;
        } catch (Exception exception) {
            consumer.shutdown();
            throw new IllegalStateException("RocketMQ platform realtime consumer startup failed", exception);
        }
    }
}
