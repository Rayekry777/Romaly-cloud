package com.roamly.merchant.service;

import com.roamly.merchant.job.MerchantRealtimeDeliveryJob;
import com.roamly.merchant.job.MerchantRealtimeSchedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class MerchantRealtimeSchedulingModeTest {
    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withPropertyValues("ray.realtime.delivery-delay-ms=1000")
                .withBean(OpenTelemetry.class, OpenTelemetry::noop)
                .withBean(MerchantRealtimeDeliveryService.class,
                        () -> mock(MerchantRealtimeDeliveryService.class))
                .withUserConfiguration(MerchantRealtimeSchedule.class, MerchantRealtimeDeliveryJob.class);
    }

    @Test
    void localScheduleIsTheOnlyModeWhenXxlJobIsDisabled() {
        context().withPropertyValues("ray.realtime.transport=rocketmq", "ray.job.enabled=false")
                .run(result -> {
                    assertThat(result).hasSingleBean(MerchantRealtimeSchedule.class);
                    assertThat(result).doesNotHaveBean(MerchantRealtimeDeliveryJob.class);
                });
    }

    @Test
    void xxlJobIsTheOnlyModeWhenEnabled() {
        context().withPropertyValues("ray.realtime.transport=rocketmq", "ray.job.enabled=true")
                .run(result -> {
                    assertThat(result).doesNotHaveBean(MerchantRealtimeSchedule.class);
                    assertThat(result).hasSingleBean(MerchantRealtimeDeliveryJob.class);
                });
    }

    @Test
    void disabledTransportDisablesBothWakeupModes() {
        context().withPropertyValues("ray.realtime.transport=disabled", "ray.job.enabled=true")
                .run(result -> {
                    assertThat(result).doesNotHaveBean(MerchantRealtimeSchedule.class);
                    assertThat(result).doesNotHaveBean(MerchantRealtimeDeliveryJob.class);
                });
    }
}
