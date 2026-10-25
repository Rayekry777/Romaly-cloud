package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.mock.env.MockEnvironment;

/** 固定finance运行边界、数据库归属和文档契约。 */
class FinanceRuntimeContractTest {
    @Test
    void applicationOwnsOnlyFinanceMapperNamespace() {
        assertNotNull(FinanceApplication.class.getAnnotation(SpringBootApplication.class));
        MapperScan scan = FinanceApplication.class.getAnnotation(MapperScan.class);
        assertNotNull(scan);
        assertEquals("com.roamly.finance", scan.value()[0]);
    }

    @Test
    void runtimeConfigurationUsesDedicatedDatabaseAndSafeDefaults() throws Exception {
        String configuration = Files.readString(Path.of("src/main/resources/application.yml"));
        assertTrue(configuration.contains("name: roamly-finance"));
        assertTrue(configuration.contains("/roamly_finance?"));
        assertTrue(configuration.contains("username: roamly_finance"));
        assertTrue(configuration.contains("enabled: ${SEATA_ENABLED:false}"));
        assertTrue(configuration.contains("clean-disabled: true"));
        assertTrue(configuration.contains("RAY_INTERNAL_PAYMENT_TRUSTED_KEYS"));
        String migration = Files.readString(Path.of(
                "src/main/resources/db/migration/V3__single_completed_payment_per_order.sql"));
        assertTrue(migration.contains("PARTIALLY_REFUNDED"));
        assertTrue(migration.contains("uk_payment_transaction_completed_order"));
    }

    @Test
    void developmentOpenApiHasFinanceIdentityAndServiceSecurity() {
        var document = new FinanceWebConfiguration(new MockEnvironment()).financeOpenApi();
        assertEquals("Roamly finance API", document.getInfo().getTitle());
        assertEquals("/api", document.getServers().getFirst().getUrl());
        assertNotNull(document.getComponents().getSecuritySchemes().get("BearerAuth"));
        assertNotNull(document.getComponents().getSecuritySchemes().get("ServiceIdentity"));
    }
}
