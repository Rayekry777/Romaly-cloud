package com.roamly.discovery;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;

class RocketMqDiscoveryShopConfigurationTest {
    private final RocketMqDiscoveryShopConfiguration configuration =
            new RocketMqDiscoveryShopConfiguration();
    private final DiscoveryShopEventConsumer listener = mock(DiscoveryShopEventConsumer.class);

    @Test
    void failsClosedBeforeStartingConsumerWhenRequiredSettingsAreMissing() {
        assertThrows(IllegalArgumentException.class, () -> configuration.discoveryShopConsumer(
                "", "access-key", "secret-value", "roamly-discovery-shop", "roamly-domain-event", listener));
        assertThrows(IllegalArgumentException.class, () -> configuration.discoveryShopConsumer(
                "rocketmq-nameserver:9876", "", "secret-value",
                "roamly-discovery-shop", "roamly-domain-event", listener));
        assertThrows(IllegalArgumentException.class, () -> configuration.discoveryShopConsumer(
                "rocketmq-nameserver:9876", "access-key", "secret value",
                "roamly-discovery-shop", "roamly-domain-event", listener));
        assertThrows(IllegalArgumentException.class, () -> configuration.discoveryShopConsumer(
                "rocketmq-nameserver:9876", "access-key", "secret-value",
                "invalid group", "roamly-domain-event", listener));
        assertThrows(IllegalArgumentException.class, () -> configuration.discoveryShopConsumer(
                "rocketmq-nameserver:9876", "access-key", "secret-value",
                "roamly-discovery-shop", "roamly.domain-event", listener));
    }
}
