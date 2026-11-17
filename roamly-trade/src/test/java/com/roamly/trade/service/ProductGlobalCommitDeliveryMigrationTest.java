package com.roamly.trade.service;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Fixes the forward-only schema contract for durable product commit callbacks. */
class ProductGlobalCommitDeliveryMigrationTest {
    @Test
    void addsOnlyTradeOwnedTechnicalDeliveryState() throws Exception {
        String sql;
        try (var stream = getClass().getResourceAsStream(
                "/db/migration/V6__product_global_commit_delivery.sql")) {
            sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        }
        assertTrue(sql.contains("create table product_global_commit_delivery"));
        assertTrue(sql.contains("primary key"));
        assertTrue(sql.contains("lease_token") && sql.contains("lease_until"));
        assertTrue(sql.contains("pending") && sql.contains("processing")
                && sql.contains("confirmed"));
        assertTrue(!sql.contains("drop table") && !sql.contains("truncate")
                && !sql.contains("delete from") && !sql.contains("foreign key"));
    }
}
