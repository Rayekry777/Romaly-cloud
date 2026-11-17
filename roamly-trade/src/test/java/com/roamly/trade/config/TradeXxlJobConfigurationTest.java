package com.roamly.trade.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class TradeXxlJobConfigurationTest {
    @Test
    void validatesRequiredTokenAndReviewedPort() {
        TradeXxlJobProperties properties = new TradeXxlJobProperties();
        properties.setAdminAddresses("http://xxl-job-admin:8080/xxl-job-admin");
        properties.setAccessToken("token");
        properties.validate();
        assertEquals(9996, properties.getPort());

        properties.setAccessToken(" ");
        assertThrows(IllegalStateException.class, properties::validate);
    }
}
