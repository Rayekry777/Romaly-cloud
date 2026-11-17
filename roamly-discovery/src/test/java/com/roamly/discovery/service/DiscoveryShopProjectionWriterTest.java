package com.roamly.discovery.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.roamly.api.discovery.DiscoveryShopSnapshot;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class DiscoveryShopProjectionWriterTest {
    @Test
    void writesCompleteSnapshotWithVersionAndOccurrenceFence() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var writer = new DiscoveryShopProjectionWriter(jdbc);
        var snapshot = new DiscoveryShopSnapshot(30, "门店", 106, 1, "美食", "火锅", "330100",
                "330106", "", "西湖", "地址", 120.1, 30.1, 80L, 12, 3, 47,
                "09:00-18:00", "ACTIVE", 9, LocalDateTime.of(2026, 11, 5, 12, 0));

        writer.apply(snapshot);

        ArgumentCaptor<Object[]> values = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(contains("VALUES(aggregate_version)=aggregate_version AND VALUES(occurred_at)>=occurred_at"),
                values.capture());
        assertTrue(java.util.Arrays.asList(values.getValue()).containsAll(
                java.util.List.of(30L, "门店", 106L, "ACTIVE", 9L)));
    }
}
