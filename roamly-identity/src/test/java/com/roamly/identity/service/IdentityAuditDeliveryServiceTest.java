package com.roamly.identity.service;

import com.roamly.identity.event.IdentityAuditPublisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

class IdentityAuditDeliveryServiceTest {
    private final IdentityAuditPublisher publisher = mock(IdentityAuditPublisher.class);
    private final IdentityAuditDeliveryService service = new IdentityAuditDeliveryService(publisher);

    @Test
    void reportsConfirmedAndRetainedDeliveriesWithoutHidingFailure() {
        when(publisher.publishNextResult()).thenReturn(
                IdentityAuditPublisher.PublishResult.CONFIRMED,
                IdentityAuditPublisher.PublishResult.RETAINED,
                IdentityAuditPublisher.PublishResult.EMPTY);

        assertEquals(new IdentityAuditDeliveryService.DeliveryResult(2, 1, 1), service.dispatchBatch());
        verify(publisher, times(3)).publishNextResult();
    }

    @Test
    void stopsWithoutClaimingBeyondTheBoundedBatch() {
        when(publisher.publishNextResult()).thenReturn(IdentityAuditPublisher.PublishResult.CONFIRMED);

        assertEquals(new IdentityAuditDeliveryService.DeliveryResult(20, 20, 0), service.dispatchBatch());
        verify(publisher, times(20)).publishNextResult();
    }

    @Test
    void emptyQueueProducesAnEmptySuccessfulBatch() {
        when(publisher.publishNextResult()).thenReturn(IdentityAuditPublisher.PublishResult.EMPTY);

        assertEquals(new IdentityAuditDeliveryService.DeliveryResult(0, 0, 0), service.dispatchBatch());
    }
}
