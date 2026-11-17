package com.roamly.merchant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.merchant.repository.ReviewMediaChangeStore;
import com.roamly.merchant.client.ReviewMediaGateway;
import com.roamly.api.platform.ReviewMediaBindingSnapshot;
import com.roamly.api.platform.ReviewMediaSummary;
import java.util.List;
import org.junit.jupiter.api.Test;

class MerchantReviewMediaRecoveryServiceTest {
    private final ReviewMediaChangeStore changes = mock(ReviewMediaChangeStore.class);
    private final ReviewMediaGateway media = mock(ReviewMediaGateway.class);
    private final MerchantReviewMediaRecoveryService service =
            new MerchantReviewMediaRecoveryService(changes, media);
    private final ReviewMediaChangeStore.RecoverableChange change =
            new ReviewMediaChangeStore.RecoverableChange("event-1", 20L, "operation-1", List.of(30L));
    private final ReviewMediaSummary summary =
            new ReviewMediaSummary("30", "/media/user/review/8/a.png", "image/png", 10, 1, 1);

    @Test
    void commitsPreparedStateAndPersistsReceipt() {
        when(changes.findRecoverable(20, MerchantReviewMediaRecoveryService.MINIMUM_AGE))
                .thenReturn(List.of(change));
        when(media.snapshotForRecovery(org.mockito.ArgumentMatchers.any())).thenReturn(
                new ReviewMediaBindingSnapshot("20", "operation-1", "PREPARED", List.of(summary)));
        when(media.commitForRecovery(org.mockito.ArgumentMatchers.eq("review-commit-event-1"),
                org.mockito.ArgumentMatchers.any())).thenReturn(
                new ReviewMediaBindingSnapshot("20", "operation-1", "COMMITTED", List.of(summary)));

        assertEquals(new MerchantReviewMediaRecoveryService.RecoveryResult(1, 1, 0), service.recoverBatch());
        verify(changes).confirm("event-1", "operation-1");
    }

    @Test
    void confirmsAlreadyCommittedStateWithoutSecondCommand() {
        when(changes.findRecoverable(20, MerchantReviewMediaRecoveryService.MINIMUM_AGE))
                .thenReturn(List.of(change));
        when(media.snapshotForRecovery(org.mockito.ArgumentMatchers.any())).thenReturn(
                new ReviewMediaBindingSnapshot("20", "operation-1", "COMMITTED", List.of(summary)));

        assertEquals(new MerchantReviewMediaRecoveryService.RecoveryResult(1, 1, 0), service.recoverBatch());
        verify(media, never()).commitForRecovery(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any());
        verify(changes).confirm("event-1", "operation-1");
    }

    @Test
    void retainsFailureWithoutWritingReceipt() {
        when(changes.findRecoverable(20, MerchantReviewMediaRecoveryService.MINIMUM_AGE))
                .thenReturn(List.of(change));
        when(media.snapshotForRecovery(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new IllegalStateException("platform unavailable"));

        assertEquals(new MerchantReviewMediaRecoveryService.RecoveryResult(1, 0, 1), service.recoverBatch());
        verify(changes, never()).confirm(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void rejectsMismatchedSnapshotWithoutWritingReceipt() {
        when(changes.findRecoverable(20, MerchantReviewMediaRecoveryService.MINIMUM_AGE))
                .thenReturn(List.of(change));
        when(media.snapshotForRecovery(org.mockito.ArgumentMatchers.any())).thenReturn(
                new ReviewMediaBindingSnapshot("20", "operation-2", "COMMITTED", List.of(summary)));

        assertEquals(new MerchantReviewMediaRecoveryService.RecoveryResult(1, 0, 1), service.recoverBatch());
        verify(changes, never()).confirm(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }
}
