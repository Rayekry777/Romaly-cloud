package com.roamly.platform.config;

import com.roamly.infrastructure.event.JdbcInbox;
import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** RocketMQ平台消费者共享的Inbox和死信生产者生命周期。 */
@Configuration
@ConditionalOnExpression("'${ray.rocketmq.audit-consumer-enabled:false}' == 'true' or '${ray.rocketmq.realtime-consumer-enabled:false}' == 'true'")
public class RocketMqPlatformCommonConfiguration {
    @Bean
    JdbcInbox platformInbox(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcInbox(jdbc, transactionManager);
    }

    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer platformDeadLetterProducer(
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
}
