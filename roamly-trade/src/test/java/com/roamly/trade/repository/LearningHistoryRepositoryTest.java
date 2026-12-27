package com.roamly.trade.repository;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

/** 覆盖同单多券、退款、撤销、未付款、其他用户及窗口外记录。 */
class LearningHistoryRepositoryTest {
    @Test
    void authoritativeRedemptionFactsOnly() {
        var db =
                new JdbcTemplate(
                        new DriverManagerDataSource(
                                "jdbc:h2:mem:"
                                        + UUID.randomUUID()
                                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1"));
        db.execute(
                "CREATE TABLE voucher_order(id BIGINT,user_id BIGINT,status VARCHAR,pay_time TIMESTAMP,after_sale_status VARCHAR)");
        db.execute(
                "CREATE TABLE user_voucher(id BIGINT,order_id BIGINT,user_id BIGINT,status VARCHAR,refund_time TIMESTAMP)");
        db.execute(
                "CREATE TABLE voucher_redemption(voucher_id BIGINT,order_id BIGINT,product_title VARCHAR,shop_name VARCHAR,redeemed_time TIMESTAMP,status VARCHAR,reversed_time TIMESTAMP)");
        for (int i = 1; i <= 8; i++) {
            db.update(
                    "INSERT INTO voucher_order VALUES(?,?,'COMPLETED',CURRENT_TIMESTAMP,'NONE')",
                    i,
                    i == 7 ? 2 : 1);
            db.update("INSERT INTO user_voucher VALUES(?,?,?,'USED',NULL)", i, i, i == 7 ? 2 : 1);
            db.update(
                    "INSERT INTO voucher_redemption VALUES(?,?,'牛肉面','测试店',CURRENT_TIMESTAMP,'SUCCEEDED',NULL)",
                    i,
                    i);
        }
        db.update(
                "INSERT INTO voucher_redemption SELECT * FROM voucher_redemption WHERE order_id=1");
        db.update("UPDATE voucher_order SET status='CANCELED' WHERE id=3");
        db.update("UPDATE voucher_order SET pay_time=NULL WHERE id=4");
        db.update(
                "UPDATE voucher_redemption SET redeemed_time=TIMESTAMP '2020-01-01 00:00:00' WHERE order_id=5");
        db.update("UPDATE voucher_order SET after_sale_status='REFUNDED' WHERE id=6");
        var history = new LearningHistoryRepository(db);
        assertEquals(3, history.recent(1).size());
        assertEquals("面食", history.recent(1).getFirst().category());
        db.update("UPDATE voucher_redemption SET status='REVERSED' WHERE order_id=1");
        db.update("UPDATE user_voucher SET status='REFUNDED' WHERE id=8");
        assertEquals(1, history.recent(1).size());
        assertEquals(1, history.recent(2).size());
    }
}
