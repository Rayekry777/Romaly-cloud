package com.roamly.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** Registers the local Redis subscriber used to close this instance's administrator SSE connections. */
@Configuration
@ConditionalOnProperty(name = "ray.realtime.redis-fanout-enabled", havingValue = "true")
public class AdminSessionInvalidationFanoutConfiguration {
    @Bean
    RedisMessageListenerContainer adminSessionInvalidationListenerContainer(
            RedisConnectionFactory connectionFactory, AdminSessionInvalidationFanout fanout) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(fanout, new ChannelTopic(AdminSessionInvalidationFanout.CHANNEL));
        return container;
    }
}
