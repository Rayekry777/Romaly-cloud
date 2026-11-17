package com.roamly.trade.service;

import com.roamly.trade.client.ProductGlobalOutcomeGateway;
import com.roamly.trade.repository.ProductGlobalCommitDeliveryRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ProductGlobalCommitDeliveryServiceTest {
    private final ProductGlobalCommitDeliveryRepository repository =
            mock(ProductGlobalCommitDeliveryRepository.class);
    private final ProductGlobalOutcomeGateway gateway = mock(ProductGlobalOutcomeGateway.class);
    private final ProductGlobalCommitDeliveryService service =
            new ProductGlobalCommitDeliveryService(repository, gateway);

    @Test
    void persistsBeforeLowLatencyConfirmationAndMarksSuccess() {
        service.confirmAfterGlobalCommit("xid-1");

        var order = inOrder(repository, gateway);
        order.verify(repository).ensure("xid-1");
        order.verify(gateway).markCommitted("xid-1");
        order.verify(repository).confirmImmediately("xid-1");
    }

    @Test
    void registersPendingDeliveryInsideTheGlobalBranch() {
        service.registerInGlobalBranch("xid-branch", "event-branch");

        verify(repository).registerInGlobalBranch("xid-branch", "event-branch");
    }

    @Test
    void retainsCallbackFailureWithoutGuessingTcOutcome() {
        doThrow(new IllegalStateException("product unavailable"))
                .when(gateway).markCommitted("xid-2");

        assertThrows(IllegalStateException.class,
                () -> service.confirmAfterGlobalCommit("xid-2"));

        verify(repository).deferImmediately(eq("xid-2"),
                eq("IllegalStateException"), eq(Duration.ofSeconds(5)));
    }

    @Test
    void stillCallsProductWhenTradePersistenceTemporarilyFails() {
        doThrow(new IllegalStateException("trade unavailable")).when(repository).ensure("xid-3");

        assertThrows(IllegalStateException.class,
                () -> service.confirmAfterGlobalCommit("xid-3"));

        verify(gateway).markCommitted("xid-3");
        verify(repository).confirmImmediately("xid-3");
    }

    @Test
    void discoversAndProcessesBoundedLeasedCallbacks() {
        var first = new ProductGlobalCommitDeliveryRepository.Delivery(
                "xid-4", "event-4", "lease-4", 1);
        var second = new ProductGlobalCommitDeliveryRepository.Delivery(
                "xid-5", "event-5", "lease-5", 2);
        when(repository.discoverCommitted()).thenReturn(2);
        when(repository.claimNext(Duration.ofSeconds(30))).thenReturn(first, second).thenReturn(null);
        when(repository.confirm(first)).thenReturn(true);
        doThrow(new IllegalStateException("product unavailable"))
                .when(gateway).markCommitted("xid-5");

        ProductGlobalCommitDeliveryService.DeliveryResult result = service.dispatchBatch();

        assertEquals(new ProductGlobalCommitDeliveryService.DeliveryResult(2, 2, 1, 1), result);
        verify(repository).confirm(first);
        verify(repository).defer(eq(second), eq("IllegalStateException"),
                eq(Duration.ofSeconds(5)));
    }

    @Test
    void lostLeaseIsNotReportedAsConfirmed() {
        var delivery = new ProductGlobalCommitDeliveryRepository.Delivery(
                "xid-lost", "event-lost", "lease-old", 1);
        when(repository.claimNext(Duration.ofSeconds(30))).thenReturn(delivery).thenReturn(null);
        when(repository.confirm(delivery)).thenReturn(false);

        ProductGlobalCommitDeliveryService.DeliveryResult result = service.dispatchBatch();

        assertEquals(new ProductGlobalCommitDeliveryService.DeliveryResult(0, 1, 0, 1), result);
    }
}
