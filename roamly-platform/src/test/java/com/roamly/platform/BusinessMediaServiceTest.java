package com.roamly.platform;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.merchant.MerchantAuthority;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

class BusinessMediaServiceTest {
    private BusinessMediaRepository repository;
    private ObjectStoragePort storage;
    private BusinessMediaService service;
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-14T02:00:00Z"), ZoneId.of("Asia/Shanghai"));

    @BeforeEach
    void setUp() {
        repository = mock(BusinessMediaRepository.class);
        storage = mock(ObjectStoragePort.class);
        var properties = new S3StorageProperties();
        properties.setTemporaryRetentionHours(24);
        service = new BusinessMediaService(repository, new BusinessImageInspector(), storage, clock, properties);
        when(storage.bucketName()).thenReturn("roamly-business");
    }

    @Test
    void uploadsVisitorLicenseWithPrivateKeyAndFrozenExpiry() throws Exception {
        when(repository.insertTemporary(any())).thenAnswer(invocation -> {
            BusinessMediaAsset value = invocation.getArgument(0);
            return new BusinessMediaAsset(7L, value.uploaderMerchantAccountId(), value.purpose(), value.status(),
                    value.bucketName(), value.objectKey(), value.originalFilename(), value.mimeType(), value.byteSize(),
                    value.width(), value.height(), null, null, null, value.expiresAt());
        });

        BusinessMediaView result = service.upload(visitor(), image(), " license ");

        assertEquals("7", result.id());
        assertEquals(BusinessMediaPurpose.LICENSE, result.purpose());
        assertEquals(LocalDateTime.of(2026, 10, 15, 10, 0), result.expiresAt());
        var key = ArgumentCaptor.forClass(String.class);
        verify(storage).put(key.capture(), org.mockito.ArgumentMatchers.eq("image/png"), any());
        org.junit.jupiter.api.Assertions.assertTrue(
                key.getValue().matches("onboarding/license/8/2026/10/[0-9a-f-]{36}\\.png"));
    }

    @Test
    void rejectsVisitorVoucherUploadBeforeReadingFile() {
        var error = assertThrows(BusinessException.class,
                () -> service.upload(visitor(), new MockMultipartFile("file", new byte[0]), "VOUCHER_COVER"));

        assertEquals(403, error.status());
        assertEquals("MERCHANT_ACTIVATION_REQUIRED", error.code());
        verify(storage, never()).put(any(), any(), any());
    }

    @Test
    void mapsStorageWriteFailureToStableUnavailableError() throws Exception {
        doThrow(new ObjectStorageException("offline", new IllegalStateException()))
                .when(storage).put(any(), any(), any());

        var error = assertThrows(BusinessException.class, () -> service.upload(visitor(), image(), "LICENSE"));

        assertEquals(503, error.status());
        assertEquals("OBJECT_STORAGE_UNAVAILABLE", error.code());
        verify(repository, never()).insertTemporary(any());
    }

    @Test
    void keepsDeleteRetryMarkerWhenObjectDeletionFails() {
        BusinessMediaAsset asset = asset(BusinessMediaStatus.TEMPORARY, LocalDateTime.now(clock).plusHours(1));
        when(repository.deleteTemporary(8L, 9L, LocalDateTime.now(clock)))
                .thenReturn(new BusinessMediaRepository.DeleteDecision(asset, true));
        doThrow(new ObjectStorageException("offline", new IllegalStateException()))
                .when(storage).delete(asset.objectKey());

        service.deleteTemporary(visitor(), 9L);

        verify(repository, never()).confirmObjectDeleted(anyLong());
    }

    @Test
    void readsOwnedUnexpiredPrivateContentAndRejectsExpired() {
        BusinessMediaAsset available = asset(BusinessMediaStatus.TEMPORARY, LocalDateTime.now(clock).plusMinutes(1));
        when(repository.find(9L)).thenReturn(Optional.of(available));
        when(storage.get(available.objectKey())).thenReturn(new ObjectStoragePort.StoredObject(new byte[] {1, 2}, "image/png"));

        var content = service.read(visitor(), 9L);

        assertArrayEquals(new byte[] {1, 2}, content.content());
        when(repository.find(9L)).thenReturn(Optional.of(
                asset(BusinessMediaStatus.TEMPORARY, LocalDateTime.now(clock))));
        assertEquals("BUSINESS_MEDIA_EXPIRED",
                assertThrows(BusinessException.class, () -> service.read(visitor(), 9L)).code());
    }

    private MerchantAuthority visitor() {
        return new MerchantAuthority("8", "VISITOR", "NOT_APPLIED", null,
                List.of("merchant:profile:read", "merchant:onboarding:write"));
    }

    private BusinessMediaAsset asset(BusinessMediaStatus status, LocalDateTime expiry) {
        return new BusinessMediaAsset(9L, 8L, BusinessMediaPurpose.LICENSE, status, "roamly-business",
                "onboarding/license/8/test.png", "test.png", "image/png", 2, 320, 320,
                null, null, null, expiry);
    }

    private MockMultipartFile image() throws Exception {
        var buffered = new BufferedImage(320, 320, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(buffered, "png", output);
        return new MockMultipartFile("file", "license.png", "image/png", output.toByteArray());
    }
}
