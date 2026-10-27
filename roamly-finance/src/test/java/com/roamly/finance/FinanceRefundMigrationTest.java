package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertTrue;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** 固定退款历史只增加商品标题快照，不引入跨库外键或破坏性迁移。 */
class FinanceRefundMigrationTest {
    @Test
    void addsProductTitleSnapshotWithoutDestructiveSql() throws Exception {
        String sql;
        try (var stream = getClass().getResourceAsStream(
                "/db/migration/V4__refund_product_snapshot.sql")) {
            sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        }
        assertTrue(sql.contains("product_title"));
        assertTrue(!sql.contains("drop table") && !sql.contains("truncate")
                && !sql.contains("delete from") && !sql.contains("references"));
    }

    @Test
    void addsOnlyOrderDecisionGuardWithoutDestructiveSql() throws Exception {
        String sql;
        try (var stream = getClass().getResourceAsStream(
                "/db/migration/V5__refund_order_decision_guard.sql")) {
            sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        }
        assertTrue(sql.contains("create table `refund_order_decision_guard`")
                && sql.contains("primary key (`order_id`)"));
        assertTrue(!sql.contains("drop table") && !sql.contains("truncate")
                && !sql.contains("delete from") && !sql.contains("references"));
    }

    @Test
    void addsOnlyMerchantDailyRefundLookupIndex() throws Exception {
        String sql;
        try (var stream = getClass().getResourceAsStream(
                "/db/migration/V6__merchant_daily_refund_lookup.sql")) {
            sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8).toLowerCase();
        }
        assertTrue(sql.contains("idx_voucher_refund_shop_processed")
                && sql.contains("`shop_id`,`processed_time`,`id`"));
        assertTrue(!sql.contains("drop table") && !sql.contains("truncate")
                && !sql.contains("delete from") && !sql.contains("references"));
    }
}
