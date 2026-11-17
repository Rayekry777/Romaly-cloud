package com.roamly.finance.config;

import com.roamly.finance.event.FinanceRefundDeadLetterPublisher;
import com.roamly.finance.event.FinanceRefundExecutionConsumer;
import com.roamly.finance.service.FinanceRefundExecutionCoordinator;

import com.roamly.infrastructure.event.JdbcInbox;
import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** 启动具备独立ACL身份、Inbox与固定死信策略的退款执行消费者。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ray.rocketmq.refund-consumer-enabled", havingValue = "true")
public class RocketMqFinanceRefundConfiguration {
    public static final String CONSUMER_GROUP = "roamly-finance-refund-consumer";

    @Bean JdbcInbox financeRefundInbox(JdbcTemplate jdbc, PlatformTransactionManager tx) {
        return new JdbcInbox(jdbc, tx);
    }

    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer financeRefundDeadLetterProducer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.dead-letter-access-key}") String accessKey,
            @Value("${ray.rocketmq.dead-letter-secret-key}") String secretKey) throws Exception {
        DefaultMQProducer producer = new DefaultMQProducer("roamly-finance-dead-letter",
                new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        producer.setNamesrvAddr(namesrv); producer.setInstanceName("roamly-finance-dead-letter");
        producer.setVipChannelEnabled(false); producer.setRetryTimesWhenSendFailed(0);
        producer.start(); return producer;
    }

    @Bean FinanceRefundDeadLetterPublisher financeRefundDeadLetterPublisher(
            @Qualifier("financeRefundDeadLetterProducer")
            DefaultMQProducer financeRefundDeadLetterProducer) {
        return new FinanceRefundDeadLetterPublisher(financeRefundDeadLetterProducer);
    }

    @Bean FinanceRefundExecutionConsumer financeRefundExecutionConsumer(
            @Qualifier("financeRefundInbox") JdbcInbox inbox,
            FinanceRefundExecutionCoordinator coordinator,
            FinanceRefundDeadLetterPublisher deadLetters, JsonMapper json) {
        return new FinanceRefundExecutionConsumer(inbox, coordinator, deadLetters, json);
    }

    @Bean(destroyMethod = "shutdown")
    DefaultMQPushConsumer financeRefundConsumer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.refund-consumer-access-key}") String accessKey,
            @Value("${ray.rocketmq.refund-consumer-secret-key}") String secretKey,
            FinanceRefundExecutionConsumer listener) {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(
                CONSUMER_GROUP,
                new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        consumer.setNamesrvAddr(namesrv); consumer.setInstanceName("roamly-finance-refund-execution");
        consumer.setVipChannelEnabled(false);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setConsumeThreadMin(1); consumer.setConsumeThreadMax(2);
        consumer.setConsumeMessageBatchMaxSize(1);
        consumer.setMaxReconsumeTimes(FinanceRefundExecutionConsumer.MAX_RECONSUME_TIMES);
        try {
            consumer.subscribe("roamly-refund-execution", "RefundExecutionRequested");
            consumer.registerMessageListener(listener); consumer.start(); return consumer;
        } catch (Exception exception) {
            consumer.shutdown();
            throw new IllegalStateException("RocketMQ finance refund consumer startup failed",
                    exception);
        }
    }
}
