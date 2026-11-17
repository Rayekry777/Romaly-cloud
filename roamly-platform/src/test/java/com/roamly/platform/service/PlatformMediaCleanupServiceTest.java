package com.roamly.platform.service;

import com.roamly.platform.config.S3StorageProperties;
import com.roamly.platform.entity.BusinessMediaAsset;
import com.roamly.platform.entity.ConsumerMediaAsset;
import com.roamly.platform.enums.BusinessMediaPurpose;
import com.roamly.platform.enums.BusinessMediaStatus;
import com.roamly.platform.exception.ObjectStorageException;
import com.roamly.platform.repository.BusinessMediaRepository;
import com.roamly.platform.repository.ConsumerMediaRepository;
import com.roamly.platform.storage.ObjectStoragePort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlatformMediaCleanupServiceTest {
    private BusinessMediaRepository business;
    private ConsumerMediaRepository consumer;
    private ObjectStoragePort storage;
    private PlatformMediaCleanupService service;
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-15T02:00:00Z"), ZoneId.of("Asia/Shanghai"));

    @BeforeEach
    void setUp() {
        business = mock(BusinessMediaRepository.class);
        consumer = mock(ConsumerMediaRepository.class);
        storage = mock(ObjectStoragePort.class);
        var properties = new S3StorageProperties();
        properties.setCleanupBatchSize(100);
        service = new PlatformMediaCleanupService(business, consumer, storage, clock, properties);
    }

    @Test
    void marksExpiredRowsThenDeletesPendingObjectsOutsideRepositoryUpdates() {
        LocalDateTime now = LocalDateTime.now(clock);
        BusinessMediaAsset businessAsset = businessAsset(11L, "onboarding/license/8/old.png");
        ConsumerMediaAsset consumerAsset = consumerAsset(12L, "/media/user/review/9/old.png");
        when(business.findExpiredTemporary(now, 100)).thenReturn(List.of(businessAsset));
        when(business.markExpiredTemporary(11L, now)).thenReturn(true);
        when(consumer.findExpiredTemporary(now, 100)).thenReturn(List.of(consumerAsset));
        when(consumer.markExpiredTemporary(12L, now)).thenReturn(true);
        when(business.findPendingObjectCleanup(100)).thenReturn(List.of(businessAsset));
        when(consumer.findPendingObjectCleanup(100)).thenReturn(List.of(consumerAsset));

        PlatformMediaCleanupService.CleanupResult result = service.cleanupOnce();

        assertEquals(new PlatformMediaCleanupService.CleanupResult(1, 1, 0, 1, 1, 0), result);
        verify(storage).delete("onboarding/license/8/old.png");
        verify(storage).delete("user/review/9/old.png");
        verify(business).confirmObjectDeleted(11L);
        verify(consumer).confirmObjectDeleted(12L);
    }

    @Test
    void retainsRetryMarkersAndContinuesWhenOneStorageDeletionFails() {
        BusinessMediaAsset businessAsset = businessAsset(21L, "onboarding/license/8/retry.png");
        ConsumerMediaAsset consumerAsset = consumerAsset(22L, "/media/user/review/9/retry.png");
        when(business.findPendingObjectCleanup(100)).thenReturn(List.of(businessAsset));
        when(consumer.findPendingObjectCleanup(100)).thenReturn(List.of(consumerAsset));
        doThrow(new ObjectStorageException("offline", new IllegalStateException()))
                .when(storage).delete(businessAsset.objectKey());

        PlatformMediaCleanupService.CleanupResult result = service.cleanupOnce();

        assertEquals(1, result.failedBusiness());
        assertEquals(1, result.deletedConsumer());
        verify(business, never()).confirmObjectDeleted(21L);
        verify(consumer).confirmObjectDeleted(22L);
    }

    @Test
    void rejectsUnsafeConsumerPathAndLeavesRetryMarker() {
        ConsumerMediaAsset invalid = consumerAsset(32L, "../outside");
        when(consumer.findPendingObjectCleanup(100)).thenReturn(List.of(invalid));

        PlatformMediaCleanupService.CleanupResult result = service.cleanupOnce();

        assertEquals(1, result.failedConsumer());
        verify(storage, never()).delete(org.mockito.ArgumentMatchers.any());
        verify(consumer, never()).confirmObjectDeleted(32L);
    }

    private BusinessMediaAsset businessAsset(Long id, String objectKey) {
        return new BusinessMediaAsset(id, 8L, BusinessMediaPurpose.LICENSE, BusinessMediaStatus.DELETED,
                "roamly-business", objectKey, "old.png", "image/png", 2, 320, 320,
                null, null, null, LocalDateTime.now(clock));
    }

    private ConsumerMediaAsset consumerAsset(Long id, String storagePath) {
        return new ConsumerMediaAsset(id, 9L, storagePath, "image/png", 2, 320, 320,
                2, null, null, LocalDateTime.now(clock));
    }
}
