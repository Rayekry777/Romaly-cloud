package com.roamly.platform;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import com.roamly.infrastructure.event.JdbcInbox;

/** Starts the platform audit consumer only after its broker ACL and database boundary are configured. */
@Configuration
@ConditionalOnProperty(name = "ray.rocketmq.audit-consumer-enabled", havingValue = "true")
public class RocketMqPlatformAuditConfiguration {
    /** Provides the platform-owned Inbox transaction boundary used by the consumer. */
    @Bean
    JdbcInbox platformAuditInbox(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcInbox(jdbc, transactionManager);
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
        try {
            consumer.subscribe("roamly-domain-event", "AdminAuditRecorded");
            consumer.registerMessageListener(listener);
            consumer.start();
            return consumer;
        } catch (Exception exception) {
            consumer.shutdown();
            throw new IllegalStateException("RocketMQ platform audit consumer startup failed", exception);
        }
    }
}
