package com.roamly.discovery.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.roamly.api.discovery.DiscoveryProductSnapshot;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class DiscoveryProductProjectionWriterTest {
    @Test
    void writesCompleteSnapshotWithVersionAndOccurrenceFence() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var writer = new DiscoveryProductProjectionWriter(jdbc);
        var snapshot = new DiscoveryProductSnapshot(41, 10, "双人餐", "周末通用", "PACKAGE",
                500L, 800L, null, 12, 8, "APPROVED", "ON_SALE", null, null, 4,
                LocalDateTime.of(2026, 11, 5, 12, 0));

        writer.apply(snapshot);

        ArgumentCaptor<Object[]> values = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(contains("VALUES(aggregate_version)>aggregate_version"), values.capture());
        assertTrue(java.util.Arrays.asList(values.getValue()).containsAll(
                java.util.List.of(41L, 10L, "双人餐", "APPROVED", 4L)));
    }
}
