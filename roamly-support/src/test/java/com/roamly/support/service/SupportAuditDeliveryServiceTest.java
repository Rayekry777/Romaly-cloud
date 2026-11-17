package com.roamly.support.service;

import com.roamly.support.event.SupportAuditPublisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

/** 固定support审计有限批次、空队列和失败后停止领取语义。 */
class SupportAuditDeliveryServiceTest {
    private final SupportAuditPublisher publisher = mock(SupportAuditPublisher.class);
    private final SupportAuditDeliveryService delivery =
            new SupportAuditDeliveryService(publisher);

    @Test
    void returnsEmptyBatchWithoutExtraClaim() {
        when(publisher.publishNext()).thenReturn(SupportAuditPublisher.PublishResult.EMPTY);

        assertEquals(new SupportAuditDeliveryService.DeliveryResult(0, 0, 0),
                delivery.dispatchBatch());
        verify(publisher).publishNext();
    }

    @Test
    void boundsConfirmedBatchAtTwentyEvents() {
        when(publisher.publishNext()).thenReturn(SupportAuditPublisher.PublishResult.CONFIRMED);

        assertEquals(new SupportAuditDeliveryService.DeliveryResult(20, 20, 0),
                delivery.dispatchBatch());
        verify(publisher, times(20)).publishNext();
    }

    @Test
    void stopsAfterFirstRetainedEvent() {
        when(publisher.publishNext()).thenReturn(
                SupportAuditPublisher.PublishResult.CONFIRMED,
                SupportAuditPublisher.PublishResult.RETAINED,
                SupportAuditPublisher.PublishResult.CONFIRMED);

        assertEquals(new SupportAuditDeliveryService.DeliveryResult(2, 1, 1),
                delivery.dispatchBatch());
        verify(publisher, times(2)).publishNext();
    }
}
