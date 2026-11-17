package com.roamly.trade.service;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class VoucherOrderExpiryMigrationTest {
    @Test
    void addsOnlyTheBoundedExpiryScanIndex() throws Exception {
        String sql = Files.readString(Path.of("src/main/resources/db/migration/"
                + "V3__order_expiry_scan_index.sql")).replaceAll("\\s+", " ").toUpperCase();

        assertTrue(sql.contains("ALTER TABLE VOUCHER_ORDER"));
        assertTrue(sql.contains("IDX_ORDER_STATUS_PAYMENT_EXPIRE "
                + "(STATUS, PAYMENT_EXPIRE_TIME, ID)"));
        assertTrue(!sql.contains("DROP "));
        assertTrue(!sql.contains("ROAMLY_"));
    }
}
