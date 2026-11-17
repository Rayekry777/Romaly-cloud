package com.roamly.merchant.service;

import com.roamly.merchant.event.MerchantDiscoveryPublisher;
import com.roamly.merchant.event.MerchantRealtimePublisher;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;

import io.opentelemetry.api.OpenTelemetry;
import java.util.Map;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class MerchantDiscoveryWiringTest {
    @Test
    void springSelectsBothQualifiedProducersWhenRealtimeAndDiscoveryAreEnabled() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("test", Map.of(
                            "ray.discovery.events.enabled", "true",
                            "ray.realtime.transport", "rocketmq")));
            context.registerBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class));
            context.registerBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class));
            context.registerBean("merchantRealtimeProducer", DefaultMQProducer.class,
                    () -> mock(DefaultMQProducer.class));
            context.registerBean("merchantDiscoveryProducer", DefaultMQProducer.class,
                    () -> mock(DefaultMQProducer.class));
            context.registerBean(OpenTelemetry.class, OpenTelemetry::noop);
            context.register(MerchantDiscoveryPublisher.class, MerchantRealtimePublisher.class);
            context.refresh();

            assertNotNull(context.getBean(MerchantDiscoveryPublisher.class));
            assertNotNull(context.getBean(MerchantRealtimePublisher.class));
        }
    }
}
