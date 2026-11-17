package com.roamly.merchant.service;

import com.roamly.merchant.event.MerchantRealtimePublisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

class MerchantRealtimeDeliveryServiceTest {
    private final MerchantRealtimePublisher publisher = mock(MerchantRealtimePublisher.class);
    private final MerchantRealtimeDeliveryService service = new MerchantRealtimeDeliveryService(publisher);

    @Test
    void reportsConfirmedAndRetainedDeliveriesWithoutHidingFailure() {
        when(publisher.publishNextResult()).thenReturn(
                MerchantRealtimePublisher.PublishResult.CONFIRMED,
                MerchantRealtimePublisher.PublishResult.RETAINED,
                MerchantRealtimePublisher.PublishResult.EMPTY);

        assertEquals(new MerchantRealtimeDeliveryService.DeliveryResult(2, 1, 1), service.dispatchBatch());
        verify(publisher, times(3)).publishNextResult();
    }

    @Test
    void stopsWithoutClaimingBeyondTheBoundedBatch() {
        when(publisher.publishNextResult()).thenReturn(MerchantRealtimePublisher.PublishResult.CONFIRMED);

        assertEquals(new MerchantRealtimeDeliveryService.DeliveryResult(20, 20, 0), service.dispatchBatch());
        verify(publisher, times(20)).publishNextResult();
    }

    @Test
    void emptyQueueProducesAnEmptySuccessfulBatch() {
        when(publisher.publishNextResult()).thenReturn(MerchantRealtimePublisher.PublishResult.EMPTY);

        assertEquals(new MerchantRealtimeDeliveryService.DeliveryResult(0, 0, 0), service.dispatchBatch());
    }
}
