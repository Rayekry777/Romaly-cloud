package com.roamly.platform.service;

import com.roamly.platform.config.S3StorageProperties;
import com.roamly.platform.entity.BusinessMediaAsset;
import com.roamly.platform.enums.BusinessMediaPurpose;
import com.roamly.platform.enums.BusinessMediaStatus;
import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.exception.ObjectStorageException;
import com.roamly.platform.repository.BusinessMediaRepository;
import com.roamly.platform.storage.BusinessImageInspector;
import com.roamly.platform.storage.ObjectStoragePort;
import com.roamly.platform.vo.BusinessMediaView;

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
import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.VoucherMediaQuery;
import com.roamly.api.platform.VoucherMediaCopyCommand;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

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
        service = new BusinessMediaService(repository, new BusinessImageInspector(), storage, clock, properties,
                mock(JdbcTemplate.class), mock(PlatformTransactionManager.class));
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

    @Test
    void returnsApplicationMediaInSnapshotOrderAndRejectsDuplicateReferences() {
        BusinessMediaAsset license = asset(9L, BusinessMediaPurpose.LICENSE);
        BusinessMediaAsset gallery = asset(10L, BusinessMediaPurpose.GALLERY);
        when(repository.findAll(List.of(9L, 10L), false)).thenReturn(Map.of(9L, license, 10L, gallery));

        var snapshot = service.applicationSnapshot(
                new ApplicationMediaCommand("8", "20", "9", List.of("10")));

        assertEquals(List.of("9", "10"), snapshot.media().stream().map(value -> value.id()).toList());
        assertEquals("LICENSE", snapshot.media().getFirst().purpose());
        var duplicate = assertThrows(BusinessException.class, () -> service.applicationSnapshot(
                new ApplicationMediaCommand("8", "20", "9", List.of("9"))));
        assertEquals("MERCHANT_APPLICATION_INCOMPLETE", duplicate.code());
    }

    @Test
    void readsOnlyMediaBoundToRequestedApplication() {
        BusinessMediaAsset bound = new BusinessMediaAsset(9L, 8L, BusinessMediaPurpose.LICENSE,
                BusinessMediaStatus.BOUND, "roamly-business", "onboarding/license/8/bound.png",
                "营业执照.png", "image/png", 2, 320, 320,
                "MERCHANT_APPLICATION", 20L, 0, null);
        when(repository.find(9L)).thenReturn(Optional.of(bound));
        when(storage.get(bound.objectKey()))
                .thenReturn(new ObjectStoragePort.StoredObject(new byte[] {1, 2}, "image/png"));

        var content = service.readApplicationContent("20", "9");

        assertArrayEquals(new byte[] {1, 2}, content.content());
        assertEquals("营业执照.png", content.filename());
        assertEquals("BUSINESS_MEDIA_NOT_FOUND", assertThrows(BusinessException.class,
                () -> service.readApplicationContent("21", "9")).code());
    }

    @Test
    void readsOnlyCoverOrDetailMediaBoundToRequestedVoucher() {
        BusinessMediaAsset bound = new BusinessMediaAsset(9L, 8L, BusinessMediaPurpose.VOUCHER_COVER,
                BusinessMediaStatus.BOUND, "roamly-business", "voucher/cover/8/bound.png",
                "券封面.png", "image/png", 2, 320, 320,
                "VOUCHER_PRODUCT", 20L, 0, null);
        when(repository.find(9L)).thenReturn(Optional.of(bound));
        when(storage.get(bound.objectKey()))
                .thenReturn(new ObjectStoragePort.StoredObject(new byte[] {1, 2}, "image/png"));

        var content = service.readVoucherContent("20", "9");

        assertArrayEquals(new byte[] {1, 2}, content.content());
        assertEquals("券封面.png", content.filename());
        assertEquals("VOUCHER_MEDIA_NOT_FOUND", assertThrows(BusinessException.class,
                () -> service.readVoucherContent("21", "9")).code());
    }

    @Test
    void copyFailsClosedBeforeMetadataWriteWhenSourceObjectIsUnavailable() {
        BusinessMediaAsset source = new BusinessMediaAsset(9L, 8L, BusinessMediaPurpose.VOUCHER_COVER,
                BusinessMediaStatus.BOUND, "roamly-business", "voucher/cover/8/source.png",
                "source.png", "image/png", 2, 320, 320,
                "VOUCHER_PRODUCT", 20L, 0, null);
        when(repository.findAll(List.of(9L), false)).thenReturn(Map.of(9L, source));
        doThrow(new ObjectStorageException("offline", new IllegalStateException()))
                .when(storage).get(source.objectKey());

        var error = assertThrows(BusinessException.class, () -> service.copyVoucher(
                "roamly-product", "voucher-copy-21",
                new VoucherMediaCopyCommand("20", "21", "8", "9", List.of(), "voucher-copy-21")));

        assertEquals(503, error.status());
        assertEquals("OBJECT_STORAGE_UNAVAILABLE", error.code());
        verify(repository, never()).insertTemporary(any());
    }

    @Test
    void returnsVoucherMediaInProductOrderAndRejectsOwnershipOrPurposeMismatch() {
        BusinessMediaAsset cover = new BusinessMediaAsset(9L, 8L, BusinessMediaPurpose.VOUCHER_COVER,
                BusinessMediaStatus.BOUND, "roamly-business", "voucher/cover/8/cover.png",
                "cover.png", "image/png", 2, 320, 320, "VOUCHER_PRODUCT", 20L, 0, null);
        BusinessMediaAsset second = new BusinessMediaAsset(11L, 8L, BusinessMediaPurpose.VOUCHER_DETAIL,
                BusinessMediaStatus.BOUND, "roamly-business", "voucher/detail/8/second.png",
                "second.png", "image/png", 2, 640, 480, "VOUCHER_PRODUCT", 20L, 1, null);
        BusinessMediaAsset first = new BusinessMediaAsset(10L, 8L, BusinessMediaPurpose.VOUCHER_DETAIL,
                BusinessMediaStatus.BOUND, "roamly-business", "voucher/detail/8/first.png",
                "first.png", "image/png", 2, 640, 480, "VOUCHER_PRODUCT", 20L, 0, null);
        when(repository.findAll(List.of(9L, 11L, 10L), false))
                .thenReturn(Map.of(9L, cover, 10L, first, 11L, second));

        var snapshot = service.voucherSnapshot("20", new VoucherMediaQuery("9", List.of("11", "10")));

        assertEquals("9", snapshot.cover().id());
        assertEquals(List.of("11", "10"), snapshot.details().stream().map(value -> value.id()).toList());
        assertEquals("VOUCHER_MEDIA_NOT_FOUND", assertThrows(BusinessException.class,
                () -> service.voucherSnapshot("21", new VoucherMediaQuery("9", List.of()))).code());
        assertEquals("VOUCHER_MEDIA_INVALID", assertThrows(BusinessException.class,
                () -> service.voucherSnapshot("20", new VoucherMediaQuery("9", List.of("9")))).code());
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

    private BusinessMediaAsset asset(Long id, BusinessMediaPurpose purpose) {
        return new BusinessMediaAsset(id, 8L, purpose, BusinessMediaStatus.TEMPORARY, "roamly-business",
                "onboarding/test/8/test.png", "test.png", "image/png", 2, 320, 320,
                null, null, null, LocalDateTime.now(clock).plusHours(1));
    }

    private MockMultipartFile image() throws Exception {
        var buffered = new BufferedImage(320, 320, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(buffered, "png", output);
        return new MockMultipartFile("file", "license.png", "image/png", output.toByteArray());
    }
}
