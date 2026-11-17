package com.roamly.merchant.service;

import com.roamly.merchant.job.MerchantReviewMediaRecoveryJob;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class MerchantReviewMediaRecoverySchedulingTest {
    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withBean(OpenTelemetry.class, OpenTelemetry::noop)
                .withBean(MerchantReviewMediaRecoveryService.class,
                        () -> mock(MerchantReviewMediaRecoveryService.class))
                .withUserConfiguration(MerchantReviewMediaRecoveryJob.class);
    }

    @Test
    void recoveryJobExistsOnlyWhenXxlJobIsEnabled() {
        context().withPropertyValues("ray.job.enabled=true")
                .run(result -> assertThat(result).hasSingleBean(MerchantReviewMediaRecoveryJob.class));
    }

    @Test
    void recoveryJobIsAbsentByDefault() {
        context().run(result -> assertThat(result).doesNotHaveBean(MerchantReviewMediaRecoveryJob.class));
    }
}
