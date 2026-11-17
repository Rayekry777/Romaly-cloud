package com.roamly.discovery.config;

import com.roamly.discovery.event.DiscoveryDeadLetterPublisher;

import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 为发现投影消费者提供独立最小权限死信生产者。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'${ray.discovery.events.enabled:false}' == 'true' or "
        + "'${ray.discovery.shop-events.enabled:false}' == 'true'")
public class RocketMqDiscoveryDeadLetterConfiguration {
    @Bean(destroyMethod = "shutdown")
    DefaultMQProducer discoveryDeadLetterProducer(
            @Value("${ray.discovery.dead-letter.namesrv-addr}") String namesrv,
            @Value("${ray.discovery.dead-letter.access-key}") String accessKey,
            @Value("${ray.discovery.dead-letter.secret-key}") String secretKey) throws Exception {
        validate(namesrv, accessKey, secretKey);
        DefaultMQProducer producer = new DefaultMQProducer("roamly-discovery-dead-letter",
                new AclClientRPCHook(new SessionCredentials(accessKey, secretKey)));
        producer.setNamesrvAddr(namesrv);
        producer.setInstanceName("roamly-discovery-dead-letter");
        producer.setVipChannelEnabled(false);
        producer.setRetryTimesWhenSendFailed(0);
        producer.setSendMsgTimeout(5000);
        producer.start();
        return producer;
    }

    @Bean
    DiscoveryDeadLetterPublisher discoveryDeadLetterPublisher(
            DefaultMQProducer discoveryDeadLetterProducer) {
        return new DiscoveryDeadLetterPublisher(discoveryDeadLetterProducer);
    }

    private void validate(String namesrv, String accessKey, String secretKey) {
        if (namesrv == null || !namesrv.matches(
                "[A-Za-z0-9._-]+:[1-9][0-9]{0,4}(?:;[A-Za-z0-9._-]+:[1-9][0-9]{0,4})*")) {
            throw new IllegalArgumentException("Discovery dead-letter nameserver is invalid");
        }
        if (accessKey == null || !accessKey.matches("[A-Za-z0-9._:-]{4,128}")
                || secretKey == null || !secretKey.matches("[\\x21-\\x7E]{8,256}")) {
            throw new IllegalArgumentException("Discovery dead-letter credentials are required");
        }
    }
}
