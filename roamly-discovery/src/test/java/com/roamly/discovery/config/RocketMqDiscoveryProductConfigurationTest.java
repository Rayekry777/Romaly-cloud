package com.roamly.discovery.config;

import com.roamly.discovery.event.DiscoveryProductEventConsumer;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;

class RocketMqDiscoveryProductConfigurationTest {
    private final RocketMqDiscoveryProductConfiguration configuration =
            new RocketMqDiscoveryProductConfiguration();
    private final DiscoveryProductEventConsumer listener = mock(DiscoveryProductEventConsumer.class);

    @Test
    void failsClosedBeforeStartingConsumerWhenRequiredSettingsAreMissing() {
        assertThrows(IllegalArgumentException.class, () -> configuration.discoveryProductConsumer(
                "", "access-key", "secret-value", "roamly-discovery-product", "roamly-domain-event", listener));
        assertThrows(IllegalArgumentException.class, () -> configuration.discoveryProductConsumer(
                "rocketmq-nameserver:9876", "", "secret-value",
                "roamly-discovery-product", "roamly-domain-event", listener));
        assertThrows(IllegalArgumentException.class, () -> configuration.discoveryProductConsumer(
                "rocketmq-nameserver:9876", "access-key", "secret value", "roamly-discovery-product",
                "roamly-domain-event", listener));
        assertThrows(IllegalArgumentException.class, () -> configuration.discoveryProductConsumer(
                "rocketmq-nameserver:9876", "access-key", "secret-value", "invalid group",
                "roamly-domain-event", listener));
        assertThrows(IllegalArgumentException.class, () -> configuration.discoveryProductConsumer(
                "rocketmq-nameserver:9876", "access-key", "secret-value",
                "roamly-discovery-product", "roamly.domain-event", listener));
    }
}
