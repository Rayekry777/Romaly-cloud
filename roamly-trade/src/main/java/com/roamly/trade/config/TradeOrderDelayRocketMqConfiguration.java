package com.roamly.trade.config;

import com.roamly.trade.event.TradeOrderDelayConsumer;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Creates separate least-privilege producer and consumer clients for delayed order closing. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ray.rocketmq.order-delay-enabled", havingValue = "true")
public class TradeOrderDelayRocketMqConfiguration {
    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer tradeOrderDelayProducer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.order-delay-producer-access-key}") String accessKey,
            @Value("${ray.rocketmq.order-delay-producer-secret-key}") String secretKey) {
        DefaultMQProducer producer = new DefaultMQProducer("roamly-trade-order-delay-producer",
                hook(accessKey, secretKey));
        producer.setNamesrvAddr(namesrv);
        producer.setInstanceName("roamly-trade-order-delay-producer");
        producer.setVipChannelEnabled(false);
        producer.setRetryTimesWhenSendFailed(0);
        producer.setSendMsgTimeout(3000);
        try {
            producer.start();
            return producer;
        } catch (Exception exception) {
            producer.shutdown();
            throw new IllegalStateException("RocketMQ trade order-delay producer startup failed", exception);
        }
    }

    @Bean(destroyMethod = "shutdown")
    DefaultMQPushConsumer tradeOrderDelayPushConsumer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.order-delay-consumer-access-key}") String accessKey,
            @Value("${ray.rocketmq.order-delay-consumer-secret-key}") String secretKey,
            TradeOrderDelayConsumer listener) {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(
                TradeOrderDelayConsumer.CONSUMER_GROUP, hook(accessKey, secretKey));
        consumer.setNamesrvAddr(namesrv);
        consumer.setInstanceName("roamly-trade-order-delay-consumer");
        consumer.setVipChannelEnabled(false);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.setConsumeThreadMin(1);
        consumer.setConsumeThreadMax(2);
        consumer.setConsumeMessageBatchMaxSize(1);
        consumer.setMaxReconsumeTimes(TradeOrderDelayConsumer.MAX_RECONSUME_TIMES);
        try {
            consumer.subscribe("roamly-order-delay", "OrderCloseScheduled");
            consumer.registerMessageListener(listener);
            consumer.start();
            return consumer;
        } catch (Exception exception) {
            consumer.shutdown();
            throw new IllegalStateException("RocketMQ trade order-delay consumer startup failed", exception);
        }
    }

    private AclClientRPCHook hook(String accessKey, String secretKey) {
        return new AclClientRPCHook(new SessionCredentials(accessKey, secretKey));
    }
}
