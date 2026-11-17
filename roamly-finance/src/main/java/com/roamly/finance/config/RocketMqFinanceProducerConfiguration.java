package com.roamly.finance.config;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 仅显式启用时启动finance领域事件生产者。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ray.rocketmq.finance-producer-enabled", havingValue = "true")
public class RocketMqFinanceProducerConfiguration {
    /** 创建使用独立ACL身份的finance生产者。 */
    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer financeEventProducer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.rocketmq.finance-producer-access-key}") String accessKey,
            @Value("${ray.rocketmq.finance-producer-secret-key}") String secretKey) throws Exception {
        DefaultMQProducer producer = new DefaultMQProducer("roamly-finance-event",
                new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        producer.setNamesrvAddr(namesrv); producer.setInstanceName("roamly-finance-event");
        producer.setVipChannelEnabled(false); producer.setRetryTimesWhenSendFailed(0);
        producer.setSendMsgTimeout(5000); producer.start();
        return producer;
    }
}
