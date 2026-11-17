package com.roamly.merchant;

import com.roamly.merchant.job.MerchantApplicationSubmissionRecoveryJob;
import com.roamly.merchant.service.MerchantApplicationSubmissionRecoveryService;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class MerchantApplicationSubmissionRecoverySchedulingTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withBean(OpenTelemetry.class, OpenTelemetry::noop)
            .withBean(MerchantApplicationSubmissionRecoveryService.class,
                    () -> org.mockito.Mockito.mock(MerchantApplicationSubmissionRecoveryService.class));

    @Test
    void registersJobWhenXxlExecutorEnabled() {
        context.withPropertyValues("ray.job.enabled=true")
                .withUserConfiguration(MerchantApplicationSubmissionRecoveryJob.class)
                .run(value -> assertNotNull(value.getBean(MerchantApplicationSubmissionRecoveryJob.class)));
    }

    @Test
    void omitsJobWhenXxlExecutorDisabled() {
        context.withPropertyValues("ray.job.enabled=false")
                .withUserConfiguration(MerchantApplicationSubmissionRecoveryJob.class)
                .run(value -> assertNull(value.getBeanProvider(
                        MerchantApplicationSubmissionRecoveryJob.class).getIfAvailable()));
    }
}
