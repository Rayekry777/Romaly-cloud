package com.roamly.merchant.service;

import com.roamly.merchant.job.MerchantDiscoveryDeliveryJob;
import com.roamly.merchant.job.MerchantDiscoverySchedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class MerchantDiscoverySchedulingModeTest {
    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withPropertyValues("ray.discovery.events.delivery-delay-ms=1000")
                .withBean(OpenTelemetry.class, OpenTelemetry::noop)
                .withBean(MerchantDiscoveryDeliveryService.class,
                        () -> mock(MerchantDiscoveryDeliveryService.class))
                .withUserConfiguration(MerchantDiscoverySchedule.class, MerchantDiscoveryDeliveryJob.class);
    }

    @Test
    void localScheduleIsTheOnlyModeWhenXxlJobIsDisabled() {
        context().withPropertyValues("ray.discovery.events.enabled=true", "ray.job.enabled=false")
                .run(result -> {
                    assertThat(result).hasSingleBean(MerchantDiscoverySchedule.class);
                    assertThat(result).doesNotHaveBean(MerchantDiscoveryDeliveryJob.class);
                });
    }

    @Test
    void xxlJobIsTheOnlyModeWhenEnabled() {
        context().withPropertyValues("ray.discovery.events.enabled=true", "ray.job.enabled=true")
                .run(result -> {
                    assertThat(result).doesNotHaveBean(MerchantDiscoverySchedule.class);
                    assertThat(result).hasSingleBean(MerchantDiscoveryDeliveryJob.class);
                });
    }

    @Test
    void disabledEventsDisableBothWakeupModes() {
        context().withPropertyValues("ray.discovery.events.enabled=false", "ray.job.enabled=true")
                .run(result -> {
                    assertThat(result).doesNotHaveBean(MerchantDiscoverySchedule.class);
                    assertThat(result).doesNotHaveBean(MerchantDiscoveryDeliveryJob.class);
                });
    }
}
