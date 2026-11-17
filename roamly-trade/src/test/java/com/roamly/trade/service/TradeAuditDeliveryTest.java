package com.roamly.trade.service;

import com.roamly.trade.event.TradeAuditPublisher;
import com.roamly.trade.job.TradeAuditDeliveryJob;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.xxl.job.core.context.XxlJobContext;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class TradeAuditDeliveryTest {
    @Test void deliveryStopsAtTwentyAndContinuesAfterRetainedMessage() {
        var publisher = mock(TradeAuditPublisher.class);
        var service = new TradeAuditDeliveryService(publisher);
        when(publisher.publishNext()).thenReturn(TradeAuditPublisher.PublishResult.RETAINED,
                TradeAuditPublisher.PublishResult.CONFIRMED, TradeAuditPublisher.PublishResult.EMPTY);
        assertEquals(new TradeAuditDeliveryService.DeliveryResult(2, 1, 1), service.dispatchBatch());
        verify(publisher, times(3)).publishNext();
        reset(publisher); when(publisher.publishNext()).thenReturn(TradeAuditPublisher.PublishResult.CONFIRMED);
        assertEquals(new TradeAuditDeliveryService.DeliveryResult(20, 20, 0), service.dispatchBatch());
        verify(publisher, times(20)).publishNext();
    }

    @Test void xxlJobReportsRetainedEventsAsFailureAndCompletedBatchAsSuccess() throws Exception {
        var service = mock(TradeAuditDeliveryService.class);
        var job = new TradeAuditDeliveryJob(service, OpenTelemetry.noop());
        assertEquals("tradeAuditDelivery", TradeAuditDeliveryJob.class.getMethod("execute").getAnnotation(XxlJob.class).value());
        for (boolean failure : new boolean[]{true, false}) {
            var context = new XxlJobContext(1, "", 1, 1, null, 0, 1);
            XxlJobContext.setXxlJobContext(context);
            try {
                when(service.dispatchBatch()).thenReturn(new TradeAuditDeliveryService.DeliveryResult(2, failure ? 1 : 2, failure ? 1 : 0));
                job.execute();
                assertEquals(failure ? XxlJobContext.HANDLE_CODE_FAIL : XxlJobContext.HANDLE_CODE_SUCCESS, context.getHandleCode());
                assertEquals(failure ? "processed=2,confirmed=1,retained=1" : "processed=2,confirmed=2,retained=0", context.getHandleMsg());
            } finally { XxlJobContext.setXxlJobContext(null); }
        }
    }

    @Test void jobIsAbsentUntilBothIndependentAuditTransportAndXxlAreEnabled() {
        var runner = new ApplicationContextRunner().withUserConfiguration(TradeAuditDeliveryJob.class)
                .withBean(TradeAuditDeliveryService.class, () -> mock(TradeAuditDeliveryService.class))
                .withBean(OpenTelemetry.class, OpenTelemetry::noop);
        runner.run(context -> assertFalse(context.containsBean("tradeAuditDeliveryJob")));
        runner.withPropertyValues("ray.trade-audit.transport=rocketmq").run(context ->
                assertFalse(context.containsBean("tradeAuditDeliveryJob")));
        runner.withPropertyValues("ray.trade-audit.transport=rocketmq", "ray.job.enabled=true").run(context ->
                assertNotNull(context.getBean(TradeAuditDeliveryJob.class)));
    }
}
