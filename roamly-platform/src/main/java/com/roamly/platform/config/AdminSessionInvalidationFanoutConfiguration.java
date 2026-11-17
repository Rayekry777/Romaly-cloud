package com.roamly.platform.config;

import com.roamly.platform.realtime.AdminSessionInvalidationFanout;
import com.roamly.platform.realtime.RealtimeRefreshFanout;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** Registers the signed Redis subscribers used for local administrator SSE side effects. */
@Configuration
@ConditionalOnProperty(name = "ray.realtime.redis-fanout-enabled", havingValue = "true")
public class AdminSessionInvalidationFanoutConfiguration {
    @Bean
    RedisMessageListenerContainer adminSessionInvalidationListenerContainer(
            RedisConnectionFactory connectionFactory, AdminSessionInvalidationFanout sessionFanout,
            RealtimeRefreshFanout refreshFanout) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(sessionFanout, new ChannelTopic(AdminSessionInvalidationFanout.CHANNEL));
        container.addMessageListener(refreshFanout, new ChannelTopic(RealtimeRefreshFanout.CHANNEL));
        return container;
    }
}
