package com.roamly.product;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** 固定product审计只有一个调度源和内网处理器名称。 */
class ProductRuntimeContractTest {
    @Test
    void xxlJobDisablesLegacyLocalSchedule() throws Exception {
        String job = Files.readString(Path.of(
                "src/main/java/com/roamly/product/ProductAuditDeliveryJob.java"));
        String fallback = Files.readString(Path.of(
                "src/main/java/com/roamly/product/ProductAuditSchedule.java"));
        String outcomeJob = Files.readString(Path.of(
                "src/main/java/com/roamly/product/ProductGlobalOutcomeRecoveryJob.java"));
        String outcomeFallback = Files.readString(Path.of(
                "src/main/java/com/roamly/product/ProductOutboxGlobalOutcomeSchedule.java"));
        assertTrue(job.contains("@XxlJob(\"productAuditDelivery\")"));
        assertTrue(job.contains("and ${ray.job.enabled:false}"));
        assertTrue(fallback.contains("and !${ray.job.enabled:false}"));
        assertTrue(outcomeJob.contains("@XxlJob(\"productGlobalOutcomeRecovery\")"));
        assertTrue(outcomeJob.contains("and ${ray.job.enabled:false}"));
        assertTrue(outcomeFallback.contains("and !${ray.job.enabled:false}"));
    }
}
