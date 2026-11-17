package com.roamly.merchant.config;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class RocketMqMerchantDiscoveryConfigurationTest {
    private final RocketMqMerchantDiscoveryConfiguration configuration =
            new RocketMqMerchantDiscoveryConfiguration();

    @Test
    void failsClosedBeforeStartingProducerWhenRequiredSettingsAreMissing() {
        assertThrows(IllegalArgumentException.class,
                () -> configuration.merchantDiscoveryProducer("", "access-key", "secret-value"));
        assertThrows(IllegalArgumentException.class,
                () -> configuration.merchantDiscoveryProducer(
                        "rocketmq-nameserver:9876", "", "secret-value"));
        assertThrows(IllegalArgumentException.class,
                () -> configuration.merchantDiscoveryProducer(
                        "rocketmq-nameserver:9876", "access-key", "secret value"));
    }
}
