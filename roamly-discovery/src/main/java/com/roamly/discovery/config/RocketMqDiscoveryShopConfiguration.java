package com.roamly.discovery.config;

import com.roamly.discovery.event.DiscoveryShopEventConsumer;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 以独立ACL账号和消费组启动门店发现消费者。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ray.discovery.shop-events.enabled", havingValue = "true")
public class RocketMqDiscoveryShopConfiguration {
    /** 单消息批次保证失败不会误确认同批无关事件。 */
    @Bean(destroyMethod = "shutdown")
    DefaultMQPushConsumer discoveryShopConsumer(
            @Value("${ray.discovery.shop-events.namesrv-addr}") String namesrv,
            @Value("${ray.discovery.shop-events.access-key}") String accessKey,
            @Value("${ray.discovery.shop-events.secret-key}") String secretKey,
            @Value("${ray.discovery.shop-events.consumer-group:roamly-discovery-shop}") String group,
            @Value("${ray.discovery.shop-events.topic:roamly-domain-event}") String topic,
            DiscoveryShopEventConsumer listener) {
        DefaultMQPushConsumer consumer = createConsumer(namesrv, accessKey, secretKey, group, topic, listener);
        try {
            consumer.start();
            return consumer;
        } catch (Exception exception) {
            consumer.shutdown();
            throw new IllegalStateException("RocketMQ discovery shop consumer startup failed", exception);
        }
    }

    /** 构造可消费首次启动前积压事件的消费者，启动动作由Bean工厂负责。 */
    DefaultMQPushConsumer createConsumer(String namesrv, String accessKey, String secretKey,
            String group, String topic, DiscoveryShopEventConsumer listener) {
        validate(namesrv, accessKey, secretKey, group, topic);
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(group,
                new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        consumer.setNamesrvAddr(namesrv);
        consumer.setInstanceName(group);
        consumer.setVipChannelEnabled(false);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.setConsumeThreadMin(1);
        consumer.setConsumeThreadMax(2);
        consumer.setConsumeMessageBatchMaxSize(1);
        consumer.setMaxReconsumeTimes(DiscoveryShopEventConsumer.MAX_RECONSUME_TIMES);
        try {
            consumer.subscribe(topic, DiscoveryShopEventConsumer.EVENT_TYPE);
            consumer.registerMessageListener(listener);
            return consumer;
        } catch (Exception exception) {
            consumer.shutdown();
            throw new IllegalStateException("RocketMQ discovery shop consumer configuration failed", exception);
        }
    }

    private void validate(String namesrv, String accessKey, String secretKey, String group, String topic) {
        if (namesrv == null || !namesrv.matches(
                "[A-Za-z0-9._-]+:[1-9][0-9]{0,4}(?:;[A-Za-z0-9._-]+:[1-9][0-9]{0,4})*")) {
            throw new IllegalArgumentException("Discovery shop RocketMQ nameserver is invalid");
        }
        if (accessKey == null || !accessKey.matches("[A-Za-z0-9._:-]{4,128}")
                || secretKey == null || !secretKey.matches("[\\x21-\\x7E]{8,256}")) {
            throw new IllegalArgumentException("Discovery shop RocketMQ credentials are required");
        }
        if (group == null || !group.matches("[A-Za-z0-9_-]{1,128}")
                || topic == null || !topic.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("Discovery shop RocketMQ group or topic is invalid");
        }
    }
}
