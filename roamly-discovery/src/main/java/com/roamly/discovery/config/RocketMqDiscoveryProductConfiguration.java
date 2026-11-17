package com.roamly.discovery.config;

import com.roamly.discovery.event.DiscoveryProductEventConsumer;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Starts the dedicated discovery product consumer only with explicit broker credentials. */
@Configuration
@ConditionalOnProperty(name = "ray.discovery.events.enabled", havingValue = "true")
public class RocketMqDiscoveryProductConfiguration {
    /** Uses one-message batches so retries never acknowledge an unrelated product event. */
    @Bean(destroyMethod = "shutdown")
    DefaultMQPushConsumer discoveryProductConsumer(
            @Value("${ray.discovery.events.namesrv-addr}") String namesrv,
            @Value("${ray.discovery.events.access-key}") String accessKey,
            @Value("${ray.discovery.events.secret-key}") String secretKey,
            @Value("${ray.discovery.events.consumer-group:roamly-discovery-product}") String group,
            @Value("${ray.discovery.events.topic:roamly-domain-event}") String topic,
            DiscoveryProductEventConsumer listener) {
        validate(namesrv, accessKey, secretKey, group, topic);
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(group,
                new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        consumer.setNamesrvAddr(namesrv);
        consumer.setInstanceName(group);
        consumer.setVipChannelEnabled(false);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setConsumeThreadMin(1);
        consumer.setConsumeThreadMax(2);
        consumer.setConsumeMessageBatchMaxSize(1);
        consumer.setMaxReconsumeTimes(DiscoveryProductEventConsumer.MAX_RECONSUME_TIMES);
        try {
            consumer.subscribe(topic, DiscoveryProductEventConsumer.EVENT_TYPE);
            consumer.registerMessageListener(listener);
            consumer.start();
            return consumer;
        } catch (Exception exception) {
            consumer.shutdown();
            throw new IllegalStateException("RocketMQ discovery product consumer startup failed", exception);
        }
    }

    private void validate(String namesrv, String accessKey, String secretKey,
            String group, String topic) {
        if (namesrv == null || !namesrv.matches(
                "[A-Za-z0-9._-]+:[1-9][0-9]{0,4}(?:;[A-Za-z0-9._-]+:[1-9][0-9]{0,4})*")) {
            throw new IllegalArgumentException("Discovery RocketMQ nameserver is invalid");
        }
        if (accessKey == null || !accessKey.matches("[A-Za-z0-9._:-]{4,128}")
                || secretKey == null || !secretKey.matches("[\\x21-\\x7E]{8,256}")) {
            throw new IllegalArgumentException("Discovery RocketMQ credentials are required");
        }
        if (group == null || !group.matches("[A-Za-z0-9_-]{1,128}")
                || topic == null || !topic.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("Discovery RocketMQ group or topic is invalid");
        }
    }
}
