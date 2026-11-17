package com.roamly.trade.mapper;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.Test;

class VoucherOrderMapperSqlTest {
    @Test
    void ownedPaymentLookupScopesOrderByUser() throws NoSuchMethodException {
        Select select = VoucherOrderMapper.class
                .getMethod("findOwnedById", Long.class, Long.class)
                .getAnnotation(Select.class);
        String sql = String.join(" ", select.value()).replaceAll("\\s+", " ").toLowerCase();

        assertTrue(sql.contains("where id=#{id} and user_id=#{userid}"));
    }

    @Test
    void formalOrderPurchaseLimitCountsEveryNonCanceledOrder() throws Exception {
        Method method = VoucherOrderMapper.class.getMethod(
                "sumNonCanceledQuantity", Long.class, Long.class);
        String sql = normalize(method.getAnnotation(Select.class).value());

        assertTrue(sql.contains("STATUS!='CANCELED'"));
        assertTrue(!sql.contains("USER_VOUCHER"));
        assertTrue(!sql.contains("PENDING_PAYMENT','PAID"));
    }

    @Test
    void scopesIdempotencyLookupToUserAndReturnsTransientDisplayAliases() throws Exception {
        Method method = VoucherOrderMapper.class.getMethod(
                "findByUserAndIdempotencyKey", Long.class, String.class);
        String sql = normalize(method.getAnnotation(Select.class).value());

        assertTrue(sql.contains("WHERE USER_ID=#{USERID} AND IDEMPOTENCY_KEY=#{KEY}"));
        assertTrue(sql.contains("NULL AS PRODUCT_TYPE"));
        assertTrue(sql.contains("NULL AS COVER_MEDIA_ID"));
    }

    @Test
    void insertsImmutableAmountsAndFifteenMinuteExpiryWithoutCrossDatabaseSql() throws Exception {
        Method method = VoucherOrderMapper.class.getMethod("insert", VoucherOrderSnapshot.class);
        String sql = normalize(method.getAnnotation(Insert.class).value());

        assertTrue(sql.contains("INSERT INTO VOUCHER_ORDER"));
        assertTrue(sql.contains("MERCHANT_SUBSIDY_AMOUNT"));
        assertTrue(sql.contains("PLATFORM_DISCOUNT_AMOUNT"));
        assertTrue(sql.contains("PAYMENT_EXPIRE_TIME"));
        assertTrue(!sql.contains("ROAMLY_PRODUCT."));
    }

    @Test
    void expiryScanIsBoundedAndConditionalCloseCannotWinAfterPayment() throws Exception {
        Method scan = VoucherOrderMapper.class.getMethod(
                "findExpiredPending", java.time.LocalDateTime.class, int.class);
        String scanSql = normalize(scan.getAnnotation(Select.class).value());
        Method close = VoucherOrderMapper.class.getMethod(
                "closeIfExpired", Long.class, java.time.LocalDateTime.class);
        String closeSql = normalize(close.getAnnotation(Update.class).value());

        assertTrue(scanSql.contains("STATUS='PENDING_PAYMENT'"));
        assertTrue(scanSql.contains("PAYMENT_EXPIRE_TIME<=#{NOW}"));
        assertTrue(scanSql.contains("ORDER BY PAYMENT_EXPIRE_TIME,ID LIMIT #{LIMIT}"));
        assertTrue(closeSql.contains("SET STATUS='CANCELED'"));
        assertTrue(closeSql.contains("ID=#{ID} AND STATUS='PENDING_PAYMENT'"));
        assertTrue(closeSql.contains("PAYMENT_EXPIRE_TIME<=#{NOW}"));
    }

    private String normalize(String[] sql) {
        return String.join(" ", sql).replaceAll("\\s+", " ").toUpperCase();
    }
}
