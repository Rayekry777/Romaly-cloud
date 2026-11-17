package com.roamly.support.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** 验证support执行器只在完整内网配置下启动。 */
class SupportXxlJobPropertiesTest {
    @Test
    void acceptsCompleteConfiguration() {
        var properties = configured();
        assertDoesNotThrow(properties::validate);
    }

    @Test
    void rejectsMissingTokenAndInvalidPort() {
        var missing = configured();
        missing.setAccessToken(" ");
        assertThrows(IllegalStateException.class, missing::validate);
        var invalid = configured();
        invalid.setPort(0);
        assertThrows(IllegalStateException.class, invalid::validate);
    }

    private SupportXxlJobProperties configured() {
        var properties = new SupportXxlJobProperties();
        properties.setAdminAddresses("http://xxl-job-admin:8080/xxl-job-admin");
        properties.setAccessToken("test-token");
        properties.setAppName("roamly-support");
        properties.setLogPath("/tmp/xxl-job");
        properties.setPort(9994);
        properties.setLogRetentionDays(30);
        return properties;
    }
}
