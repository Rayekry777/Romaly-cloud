package com.roamly.discovery.repository;

import com.roamly.discovery.dto.DiscoveryQuery;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class DiscoveryProjectionRepositoryTest {
    @Test
    void voucherRankingUsesAnExpressionWhenKeywordIsAbsent() {
        DiscoveryQuery query = new DiscoveryQuery("330100", 1L, null, null,
                "RECOMMENDED", null, null, null, 0, 10,
                LocalDateTime.parse("2026-11-16T23:00:00"));

        String sql = DiscoveryProjectionRepository.voucherSql(query);

        assertFalse(sql.contains("ORDER BY 0 DESC"));
        assertTrue(sql.contains("CASE WHEN :keyword IS NOT NULL"));
        assertTrue(sql.contains("keyword_matched"));
    }

    @Test
    void keywordAndNoKeywordShareTheMonolithRankingExpression() {
        DiscoveryQuery query = new DiscoveryQuery("330100", 1L, null, "咖啡",
                "RECOMMENDED", null, null, null, 0, 10,
                LocalDateTime.parse("2026-11-16T23:00:00"));

        String sql = DiscoveryProjectionRepository.voucherSql(query);

        assertTrue(sql.contains("p.title LIKE CONCAT('%',:keyword,'%')"));
        assertTrue(sql.contains("p.sub_title LIKE CONCAT('%',:keyword,'%')"));
        assertTrue(sql.contains("THEN 1 ELSE 0 END DESC"));
    }
}
