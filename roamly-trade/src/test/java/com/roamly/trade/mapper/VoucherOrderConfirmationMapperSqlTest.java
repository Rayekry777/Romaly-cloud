package com.roamly.trade.mapper;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

class VoucherOrderConfirmationMapperSqlTest {
    @Test
    void preservesMonolithPurchaseLimitOccupancyRules() throws Exception {
        Method method = VoucherOrderConfirmationMapper.class.getMethod(
                "sumActivePurchaseQuantity", Long.class, Long.class);
        String sql = String.join(" ", method.getAnnotation(Select.class).value())
                .replaceAll("\\s+", " ").toUpperCase();

        assertTrue(sql.contains("STATUS IN ('PENDING_PAYMENT','PAID')"));
        assertTrue(sql.contains("V.STATUS IN ('EXPIRED','REFUNDED')"));
        assertTrue(sql.contains("NOT EXISTS"));
    }
}
