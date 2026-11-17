package com.roamly.merchant.service;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class MerchantDiscoveryMigrationContractTest {
    @Test
    void v5AddsIndependentDiscoveryVersionAndBackfillsBusinessVersion() throws Exception {
        String sql = Files.readString(Path.of(
                "src/main/resources/db/migration/V5__shop_discovery_version.sql"))
                .replaceAll("\\s+", " ").toLowerCase();
        assertTrue(sql.contains("add column discovery_version bigint unsigned not null default 0"));
        assertTrue(sql.contains("update shop set discovery_version=version"));
        assertTrue(sql.contains("update_time=update_time"));
    }
}
