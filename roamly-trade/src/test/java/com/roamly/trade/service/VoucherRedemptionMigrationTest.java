package com.roamly.trade.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class VoucherRedemptionMigrationTest {
    @Test
    void addsDurableOneShotPreviewBoundaryWithoutDestructiveSql() throws Exception {
        String sql;
        try (var stream = getClass().getResourceAsStream(
                "/db/migration/V4__redemption_preview_token_dedup.sql")) {
            sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        }
        assertTrue(sql.contains("preview_token_hash"));
        assertTrue(sql.contains("unique index `uk_voucher_redemption_preview_token`"));
        assertTrue(!sql.contains("drop table") && !sql.contains("truncate"));
    }
}
