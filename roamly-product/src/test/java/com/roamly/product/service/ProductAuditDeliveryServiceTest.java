package com.roamly.product.service;

import com.roamly.product.event.ProductAuditPublisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

/** 固定product审计有限批次和保留事件后继续处理的既有语义。 */
class ProductAuditDeliveryServiceTest {
    private final ProductAuditPublisher publisher = mock(ProductAuditPublisher.class);
    private final ProductAuditDeliveryService delivery =
            new ProductAuditDeliveryService(publisher);

    @Test
    void returnsEmptyBatchWithoutExtraClaim() {
        when(publisher.publishNext()).thenReturn(ProductAuditPublisher.PublishResult.EMPTY);
        assertEquals(new ProductAuditDeliveryService.DeliveryResult(0, 0, 0),
                delivery.dispatchBatch());
        verify(publisher).publishNext();
    }

    @Test
    void boundsConfirmedBatchAtTwentyEvents() {
        when(publisher.publishNext()).thenReturn(ProductAuditPublisher.PublishResult.CONFIRMED);
        assertEquals(new ProductAuditDeliveryService.DeliveryResult(20, 20, 0),
                delivery.dispatchBatch());
        verify(publisher, times(20)).publishNext();
    }

    @Test
    void continuesAfterRetainedEventAndReportsIt() {
        when(publisher.publishNext()).thenReturn(
                ProductAuditPublisher.PublishResult.RETAINED,
                ProductAuditPublisher.PublishResult.CONFIRMED,
                ProductAuditPublisher.PublishResult.EMPTY);
        assertEquals(new ProductAuditDeliveryService.DeliveryResult(2, 1, 1),
                delivery.dispatchBatch());
        verify(publisher, times(3)).publishNext();
    }
}
