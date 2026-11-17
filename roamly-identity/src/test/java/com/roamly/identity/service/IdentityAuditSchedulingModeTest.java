package com.roamly.identity.service;

import com.roamly.identity.job.IdentityAuditDeliveryJob;
import com.roamly.identity.job.IdentityAuditSchedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class IdentityAuditSchedulingModeTest {
    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withPropertyValues("ray.audit.delivery-delay-ms=1000")
                .withBean(OpenTelemetry.class, OpenTelemetry::noop)
                .withBean(IdentityAuditDeliveryService.class,
                        () -> mock(IdentityAuditDeliveryService.class))
                .withUserConfiguration(IdentityAuditSchedule.class, IdentityAuditDeliveryJob.class);
    }

    @Test
    void localScheduleIsTheOnlyModeWhenXxlJobIsDisabled() {
        context().withPropertyValues("ray.audit.delivery-enabled=true", "ray.job.enabled=false")
                .run(result -> {
                    assertThat(result).hasSingleBean(IdentityAuditSchedule.class);
                    assertThat(result).doesNotHaveBean(IdentityAuditDeliveryJob.class);
                });
    }

    @Test
    void xxlJobIsTheOnlyModeWhenEnabled() {
        context().withPropertyValues("ray.audit.delivery-enabled=true", "ray.job.enabled=true")
                .run(result -> {
                    assertThat(result).doesNotHaveBean(IdentityAuditSchedule.class);
                    assertThat(result).hasSingleBean(IdentityAuditDeliveryJob.class);
                });
    }

    @Test
    void deliverySwitchDisablesBothWakeupModes() {
        context().withPropertyValues("ray.audit.delivery-enabled=false", "ray.job.enabled=true")
                .run(result -> {
                    assertThat(result).doesNotHaveBean(IdentityAuditSchedule.class);
                    assertThat(result).doesNotHaveBean(IdentityAuditDeliveryJob.class);
                });
    }
}
