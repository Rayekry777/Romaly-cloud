package com.roamly.platform;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import com.roamly.infrastructure.event.JdbcInbox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Starts the platform audit consumer only after its broker ACL and database boundary are configured. */
@Configuration
@ConditionalOnProperty(name = "ray.rocketmq.audit-consumer-enabled", havingValue = "true")
public class RocketMqPlatformAuditConfiguration {
    private static final Logger log = LoggerFactory.getLogger(RocketMqPlatformAuditConfiguration.class);
    /** Provides the platform-owned Inbox transaction boundary used by the consumer. */
    @Bean
    JdbcInbox platformAuditInbox(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcInbox(jdbc, transactionManager);
    }

    /** Creates the separately authorized producer used only after consumer retries are exhausted. */
    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer platformAuditDeadLetterProducer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.dead-letter-access-key}") String accessKey,
            @Value("${ray.rocketmq.dead-letter-secret-key}") String secretKey) throws Exception {
        DefaultMQProducer producer = new DefaultMQProducer("roamly-platform-dead-letter",
            new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        producer.setNamesrvAddr(namesrv);
        producer.setInstanceName("roamly-platform-dead-letter");
        producer.setVipChannelEnabled(false);
        producer.setRetryTimesWhenSendFailed(0);
        producer.setSendMsgTimeout(5000);
        producer.start();
        return producer;
    }

    /** Wraps the dedicated producer so the listener can acknowledge only after SEND_OK. */
    @Bean
    PlatformAuditDeadLetterPublisher platformAuditDeadLetterPublisher(
            DefaultMQProducer platformAuditDeadLetterProducer) {
        return new PlatformAuditDeadLetterPublisher(platformAuditDeadLetterProducer);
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
