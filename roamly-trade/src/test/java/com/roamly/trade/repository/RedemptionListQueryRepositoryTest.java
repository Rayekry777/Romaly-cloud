package com.roamly.trade.repository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.trade.repository.RedemptionListQueryRepository.Filter;
import com.roamly.trade.repository.RedemptionListQueryRepository.Cursor;
import java.time.LocalDateTime;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.Invocation;
import org.springframework.jdbc.core.JdbcTemplate;

/** 固定本库边界、参数化关键词、原通配语义、半开日期和long分页参数。 */
class RedemptionListQueryRepositoryTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final RedemptionListQueryRepository repository = new RedemptionListQueryRepository(jdbc);

    @Test void enforcesShopRawStatusAndHalfOpenDatesBeforeStableLongPagination() {
        var from = LocalDateTime.of(2026, 1, 1, 12, 0);
        repository.page(new Filter(3L, "REVERSIBLE", " 中文%_ ", from, from.plusDays(1)), 214_748_364_600L, 100);
        var call = invocation("query");
        String sql = (String) call.getRawArguments()[0];
        Object[] values = (Object[]) call.getRawArguments()[2];
        assertTrue(sql.contains("shop_id=? AND status=? AND redeemed_time>=? AND redeemed_time<?"));
        assertTrue(sql.contains("ORDER BY redeemed_time DESC,id DESC LIMIT ? OFFSET ?"));
        assertArrayEquals(new Object[]{3L, "SUCCEEDED", from, from.plusDays(1), "% 中文%_ %", "% 中文%_ %", 100, 214_748_364_600L}, values);
        assertFalse(sql.contains("voucher_refund")); assertFalse(sql.contains("settlement_item")); assertFalse(sql.contains("fund_ledger_entry"));
    }

    @Test void twelveDigitKeywordChecksOrderIdAndSha256VoucherCodeWithoutExposingRawCodeInSql() {
        repository.count(new Filter(3L, "REFUNDED", "123456789012", null, null));
        var call = invocation("queryForObject");
        String sql = (String) call.getRawArguments()[0];
        Object[] values = (Object[]) call.getRawArguments()[2];
        assertTrue(sql.contains("OR order_id=? OR voucher_id=(SELECT id FROM user_voucher WHERE voucher_code_hmac=? LIMIT 1)"));
        assertFalse(sql.contains("123456789012")); assertFalse(sql.contains("status=?"));
        assertArrayEquals(new Object[]{3L, "%123456789012%", "%123456789012%", 123456789012L,
                "2a33349e7e606a8ad2e30e3c84521f9377450cf09083e162e0a9b1480ce0f972"}, values);
    }

    @Test void numericMatchingPreservesLongParseBehaviorAndRejectsOverflowAsNumericOnly() {
        for (String keyword : new String[]{"+9", "0009", "9223372036854775807"}) {
            clearInvocations(jdbc);
            repository.count(new Filter(3L, "ALL", keyword, null, null));
            var call = invocation("queryForObject");
            assertTrue(((String) call.getRawArguments()[0]).contains("OR order_id=?"));
            var values = (Object[]) call.getRawArguments()[2];
            assertEquals(Long.parseLong(keyword), values[3]);
        }
        for (String keyword : new String[]{"0", "-1", "9223372036854775808", "x' OR 1=1--"}) {
            clearInvocations(jdbc);
            repository.count(new Filter(3L, "ALL", keyword, null, null));
            var call = invocation("queryForObject");
            String sql = (String) call.getRawArguments()[0];
            assertFalse(sql.contains("OR order_id=?"));
            assertEquals(3, ((Object[]) call.getRawArguments()[2]).length);
            assertFalse(sql.contains(keyword));
        }
    }

    @Test void reversedFiltersRawStatusWhileAdminDoesNotRestrictShopOrDerivedStatus() {
        repository.count(new Filter(3L, "REVERSED", null, null, null));
        assertArrayEquals(new Object[]{3L, "REVERSED"}, (Object[]) invocation("queryForObject").getRawArguments()[2]);
        clearInvocations(jdbc);
        repository.count(new Filter(null, null, null, null, null));
        var call = invocation("queryForObject");
        assertEquals("SELECT COUNT(*) FROM voucher_redemption WHERE 1=1", call.getRawArguments()[0]);
        assertTrue(Arrays.asList((Object[]) call.getRawArguments()[2]).isEmpty());
    }

    @Test void refusesUnboundedOrNegativeCandidateReads() {
        var filter = new Filter(3L, "ALL", null, null, null);
        assertThrows(IllegalArgumentException.class, () -> repository.page(filter, -1, 100));
        assertThrows(IllegalArgumentException.class, () -> repository.page(filter, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> repository.page(filter, 0, 101));
        verifyNoInteractions(jdbc);
    }

    @Test void candidateCursorUsesStrictTimeAndIdKeysWithoutOffsetAndPreservesLongIdPrecision() {
        var time = LocalDateTime.of(2026, 1, 1, 12, 0);
        var filter = new Filter(3L, "REDEEMED", null, null, null);
        repository.candidates(filter, new Cursor(time, 9_007_199_254_740_993L));
        var call = invocation("query");
        String sql = (String) call.getRawArguments()[0];
        assertTrue(sql.contains("AND (redeemed_time<? OR (redeemed_time=? AND id<?))"));
        assertTrue(sql.contains("ORDER BY redeemed_time DESC,id DESC LIMIT ?"));
        assertFalse(sql.contains("OFFSET"));
        assertArrayEquals(new Object[]{3L, "SUCCEEDED", time, time, 9_007_199_254_740_993L, 100},
                (Object[]) call.getRawArguments()[2]);
        clearInvocations(jdbc);
        repository.candidates(filter, null);
        call = invocation("query");
        assertFalse(((String) call.getRawArguments()[0]).contains("id<?"));
        assertArrayEquals(new Object[]{3L, "SUCCEEDED", 100}, (Object[]) call.getRawArguments()[2]);
    }

    @Test void cursorRequiresTheNonNullTimestampAndPositiveIdGuaranteedByDdl() {
        var time = LocalDateTime.of(2026, 1, 1, 12, 0);
        assertThrows(NullPointerException.class, () -> new Cursor(null, 9L));
        assertThrows(IllegalArgumentException.class, () -> new Cursor(time, null));
        assertThrows(IllegalArgumentException.class, () -> new Cursor(time, 0L));
        verifyNoInteractions(jdbc);
    }

    private Invocation invocation(String method) {
        return mockingDetails(jdbc).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals(method)).reduce((left, right) -> right).orElseThrow();
    }
}
