package com.roamly.trade.config;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 仅在显式启用时创建权限受限的交易审计生产者。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "ray.trade-audit.transport", havingValue = "rocketmq")
public class RocketMqTradeAuditConfiguration {
    /** 启动只允许发布领域事件Topic的trade生产者。 */
    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer tradeAuditProducer(
            @Value("${ray.rocketmq.namesrv-addr}") String namesrv,
            @Value("${ray.trade-audit.access-key}") String accessKey,
            @Value("${ray.trade-audit.secret-key}") String secretKey) {
        DefaultMQProducer producer = new DefaultMQProducer("roamly-trade-audit",
                new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        producer.setNamesrvAddr(namesrv);
        producer.setInstanceName("roamly-trade-audit");
        producer.setVipChannelEnabled(false);
        producer.setRetryTimesWhenSendFailed(0);
        producer.setSendMsgTimeout(3000);
        try {
            producer.start();
            return producer;
        } catch (Exception exception) {
            producer.shutdown();
            throw new IllegalStateException("RocketMQ trade audit producer startup failed", exception);
        }
    }
}
