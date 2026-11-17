package com.roamly.discovery.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class DiscoveryMigrationContractTest {
    @Test
    void v3CreatesOnlyOwnedProjectionStructuresWithoutCrossDatabaseReferences() throws Exception {
        String sql = Files.readString(Path.of("src/main/resources/db/migration/V3__discovery_projections.sql"));
        String normalized = sql.toLowerCase(Locale.ROOT);
        assertEquals(3, normalized.split("create table ", -1).length - 1);
        assertTrue(normalized.contains("create table shop_discovery_projection"));
        assertTrue(normalized.contains("create table product_discovery_projection"));
        assertTrue(normalized.contains("create table discovery_projection_checkpoint"));
        assertFalse(normalized.contains("foreign key"));
        assertFalse(normalized.contains("drop table"));
        assertFalse(normalized.contains("roamly_merchant."));
        assertFalse(normalized.contains("roamly_product."));
        assertFalse(normalized.contains("roamly_trade."));
    }

    @Test
    void v4AddsRestartMarkersAndFencedCheckpointWithoutBusinessTables() throws Exception {
        String sql = Files.readString(Path.of(
                "src/main/resources/db/migration/V4__restartable_projection_bootstrap.sql"));
        String normalized = sql.toLowerCase(Locale.ROOT);
        assertTrue(normalized.contains("bootstrap_run_id"));
        assertTrue(normalized.contains("cursor_id"));
        assertTrue(normalized.contains("run_state"));
        assertTrue(normalized.contains("started_at"));
        assertFalse(normalized.contains("create table shop"));
        assertFalse(normalized.contains("create table voucher_product"));
        assertFalse(normalized.contains("roamly_merchant."));
        assertFalse(normalized.contains("roamly_product."));
    }
}
