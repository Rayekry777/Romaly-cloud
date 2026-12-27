package com.roamly.platform.service;

import com.roamly.platform.repository.AiConfigRepository.Revision;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 仅凭本地汇总回执确定告警值；版本切换不产生新时序。 */
class AiReleaseMonitorTest {
    @Test
    void distinguishesPendingStaleMismatchFailureRecoveryAndMissingData() {
        var meters = new SimpleMeterRegistry();
        try {
            var monitor = new AiReleaseMonitor();
            monitor.bindTo(meters);
            var gauge = meters.get("roamly.voice.release.unconfirmed").gauge();
            assertEquals(-1, gauge.value());
            monitor.observe(target(0), Map.of("status", "PENDING"));
            assertEquals(-1, gauge.value());
            monitor.observe(target(32), Map.of("status", "PARTIAL"));
            assertEquals(1, gauge.value());
            monitor.observe(target(0), Map.of("status", "ACTIVE"));
            assertEquals(0, gauge.value());
            monitor.observe(target(0), Map.of("status", "PENDING", "instances", List.of(Map.of("revision", "1"))));
            assertEquals(1, gauge.value());
            monitor.observe(target(0), Map.of("status", "ACTIVE"));
            assertEquals(0, gauge.value());
            monitor.observe(target(0), Map.of("status", "FAILED"));
            assertEquals(1, gauge.value());
            monitor.unknown();
            assertEquals(-1, gauge.value());
            assertEquals(1, meters.getMeters().size());
        } finally {
            meters.close();
        }
    }

    private Revision target(int age) {
        return new Revision(2, "RELEASE", 0, 1L, "{}", "sha", 1, "测试", "key", "a,b",
                Instant.now().minusSeconds(age));
    }
}
