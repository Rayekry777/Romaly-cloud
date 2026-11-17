package com.roamly.trade.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** 固定退款规则只作为发券快照前向增加，不允许破坏既有交易事实。 */
class VoucherRefundReservationMigrationTest {
    @Test
    void addsRefundPolicySnapshotsWithoutDestructiveSql() throws Exception {
        String sql;
        try (var stream = getClass().getResourceAsStream(
                "/db/migration/V5__voucher_refund_policy_snapshot.sql")) {
            sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        }
        assertTrue(sql.contains("refund_anytime"));
        assertTrue(sql.contains("refund_expired"));
        assertTrue(!sql.contains("drop table") && !sql.contains("truncate")
                && !sql.contains("delete from"));
    }
}
