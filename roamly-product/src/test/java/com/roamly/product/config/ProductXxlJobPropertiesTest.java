package com.roamly.product.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** 验证product执行器在监听端口创建前拒绝不完整配置。 */
class ProductXxlJobPropertiesTest {
    @Test
    void acceptsCompleteInternalConfiguration() {
        ProductXxlJobProperties properties = complete();
        assertDoesNotThrow(properties::validate);
    }

    @Test
    void rejectsMissingTokenAndInvalidPort() {
        ProductXxlJobProperties properties = complete();
        properties.setAccessToken(" ");
        assertThrows(IllegalStateException.class, properties::validate);

        properties = complete();
        properties.setPort(0);
        assertThrows(IllegalStateException.class, properties::validate);
    }

    private ProductXxlJobProperties complete() {
        ProductXxlJobProperties properties = new ProductXxlJobProperties();
        properties.setAdminAddresses("http://xxl-job-admin:8080/xxl-job-admin");
        properties.setAccessToken("test-token");
        properties.setAddress("http://product:9993");
        return properties;
    }
}
