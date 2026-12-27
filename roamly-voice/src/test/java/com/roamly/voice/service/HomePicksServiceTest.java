package com.roamly.voice.service;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HomePicksServiceTest {
    private static final Instant NOON = Instant.parse("2026-01-02T04:00:00Z");
    private final HomePicksService.Candidate a = new HomePicksService.Candidate(
            "1", "甲", "a,b", "面食", true, 44, 48L, "双人", 7900L);
    private final HomePicksService.Candidate b = new HomePicksService.Candidate(
            "2", "乙", null, "电影", false, 45, 89L, null, null);
    @Test void matchesOnlyAvailableEvidence() {
        var items = List.of(a, a, b);
        var result = HomePicksService.rank("610100", items, Map.of(), "", NOON);
        assertEquals("CITY", result.mode());
        assertEquals(2, result.items().size());
        var first = result.items().get(0);
        assertEquals("a", first.cover());
        assertEquals(4.4, first.score());
        assertEquals(4800L, first.avgPriceCents());
        assertEquals(7900L, first.voucherPriceCents());
        assertEquals("2", HomePicksService.rank("610100", items, Map.of(), "小雨", NOON).items().get(0).shopId());
        var personal = HomePicksService.rank("610100", items, Map.of("电影", "多推荐"), "", NOON);
        assertEquals("PERSONALIZED", personal.mode());
        assertEquals("2", personal.items().get(0).shopId());
        assertTrue(HomePicksService.rank("610100", List.of(), Map.of(), "", NOON).items().isEmpty());
    }
}
