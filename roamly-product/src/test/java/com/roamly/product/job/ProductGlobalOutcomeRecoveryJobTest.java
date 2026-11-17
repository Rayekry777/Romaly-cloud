package com.roamly.product.job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.infrastructure.event.SeataOutboxOutcomeRecovery;
import com.xxl.job.core.context.XxlJobContext;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ProductGlobalOutcomeRecoveryJobTest {
    @Test
    void reportsHeldXidsAsFailureAndResolvedBatchAsSuccess() throws Exception {
        SeataOutboxOutcomeRecovery recovery = mock(SeataOutboxOutcomeRecovery.class);
        ProductGlobalOutcomeRecoveryJob job = new ProductGlobalOutcomeRecoveryJob(
                recovery, OpenTelemetry.noop());
        assertEquals("productGlobalOutcomeRecovery",
                ProductGlobalOutcomeRecoveryJob.class.getMethod("execute")
                        .getAnnotation(XxlJob.class).value());

        for (boolean held : new boolean[] {true, false}) {
            XxlJobContext context = new XxlJobContext(1, "", 1, 1, null, 0, 1);
            XxlJobContext.setXxlJobContext(context);
            try {
                when(recovery.recover(Duration.ofSeconds(1), 20)).thenReturn(
                        new SeataOutboxOutcomeRecovery.Batch(2, 1, held ? 0 : 1,
                                held ? 1 : 0, 0));
                job.execute();
                assertEquals(held ? XxlJobContext.HANDLE_CODE_FAIL
                                : XxlJobContext.HANDLE_CODE_SUCCESS,
                        context.getHandleCode());
            } finally {
                XxlJobContext.setXxlJobContext(null);
            }
        }
        verify(recovery, org.mockito.Mockito.times(2)).recover(Duration.ofSeconds(1), 20);
    }

    @Test
    void jobRequiresBothSeataAndXxlJob() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(ProductGlobalOutcomeRecoveryJob.class)
                .withBean(SeataOutboxOutcomeRecovery.class,
                        () -> mock(SeataOutboxOutcomeRecovery.class))
                .withBean(OpenTelemetry.class, OpenTelemetry::noop);
        runner.run(context -> assertFalse(context.containsBean("productGlobalOutcomeRecoveryJob")));
        runner.withPropertyValues("seata.enabled=true").run(context ->
                assertFalse(context.containsBean("productGlobalOutcomeRecoveryJob")));
        runner.withPropertyValues("seata.enabled=true", "ray.job.enabled=true").run(context ->
                assertNotNull(context.getBean(ProductGlobalOutcomeRecoveryJob.class)));
    }
}
