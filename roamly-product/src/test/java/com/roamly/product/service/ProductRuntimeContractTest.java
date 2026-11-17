package com.roamly.product.service;

import com.roamly.product.job.ProductAuditDeliveryJob;
import com.roamly.product.job.ProductAuditSchedule;
import com.roamly.product.job.ProductGlobalOutcomeRecoveryJob;
import com.roamly.product.job.ProductOutboxGlobalOutcomeSchedule;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** 固定product审计只有一个调度源和内网处理器名称。 */
class ProductRuntimeContractTest {
    @Test
    void xxlJobDisablesLegacyLocalSchedule() throws Exception {
        String job = Files.readString(Path.of(
                "src/main/java/com/roamly/product/job/ProductAuditDeliveryJob.java"));
        String fallback = Files.readString(Path.of(
                "src/main/java/com/roamly/product/job/ProductAuditSchedule.java"));
        String outcomeJob = Files.readString(Path.of(
                "src/main/java/com/roamly/product/job/ProductGlobalOutcomeRecoveryJob.java"));
        String outcomeFallback = Files.readString(Path.of(
                "src/main/java/com/roamly/product/job/ProductOutboxGlobalOutcomeSchedule.java"));
        assertTrue(job.contains("@XxlJob(\"productAuditDelivery\")"));
        assertTrue(job.contains("and ${ray.job.enabled:false}"));
        assertTrue(fallback.contains("and !${ray.job.enabled:false}"));
        assertTrue(outcomeJob.contains("@XxlJob(\"productGlobalOutcomeRecovery\")"));
        assertTrue(outcomeJob.contains("and ${ray.job.enabled:false}"));
        assertTrue(outcomeFallback.contains("and !${ray.job.enabled:false}"));
    }
}
