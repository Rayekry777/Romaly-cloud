package com.roamly.platform.service;

import com.roamly.platform.entity.ConsumerMediaAsset;
import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.exception.ObjectStorageException;
import com.roamly.platform.repository.ConsumerMediaRepository;
import com.roamly.platform.storage.ConsumerImageInspector;
import com.roamly.platform.storage.ObjectStoragePort;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class ConsumerMediaPublicContentTest {
    private static final String PATH = "/media/user/review/8/2026/10/123e4567-e89b-12d3-a456-426614174000.png";
    private ConsumerMediaRepository repository;
    private ObjectStoragePort storage;
    private ConsumerMediaService service;

    @BeforeEach
    void setUp() {
        repository = mock(ConsumerMediaRepository.class);
        storage = mock(ObjectStoragePort.class);
        service = new ConsumerMediaService(repository, new ConsumerImageInspector(), storage,
                Clock.systemUTC(), mock(JdbcTemplate.class), mock(PlatformTransactionManager.class), 24);
    }

    @Test
    void readsExistingPublicConsumerMediaFromPrivateStorage() {
        when(repository.findByStoragePath(PATH)).thenReturn(Optional.of(asset(1)));
        when(storage.get("user/review/8/2026/10/123e4567-e89b-12d3-a456-426614174000.png"))
                .thenReturn(new ObjectStoragePort.StoredObject(new byte[] {1, 2, 3}, "application/octet-stream"));

        var result = service.readPublic(PATH);

        assertArrayEquals(new byte[] {1, 2, 3}, result.content());
        assertEquals("image/png", result.mimeType());
    }

    @Test
    void hidesUnknownAndDeletedMedia() {
        when(repository.findByStoragePath(PATH)).thenReturn(Optional.empty(), Optional.of(asset(2)));

        var missing = assertThrows(BusinessException.class, () -> service.readPublic(PATH));
        var deleted = assertThrows(BusinessException.class, () -> service.readPublic(PATH));

        assertEquals(404, missing.status());
        assertEquals("MEDIA_NOT_FOUND", missing.code());
        assertEquals(404, deleted.status());
        assertEquals("MEDIA_NOT_FOUND", deleted.code());
    }

    @Test
    void failsClosedWhenPrivateStorageCannotBeRead() {
        when(repository.findByStoragePath(PATH)).thenReturn(Optional.of(asset(1)));
        when(storage.get("user/review/8/2026/10/123e4567-e89b-12d3-a456-426614174000.png"))
                .thenThrow(new ObjectStorageException("offline", new IllegalStateException()));

        var error = assertThrows(BusinessException.class, () -> service.readPublic(PATH));

        assertEquals(503, error.status());
        assertEquals("OBJECT_STORAGE_UNAVAILABLE", error.code());
    }

    private ConsumerMediaAsset asset(int status) {
        return new ConsumerMediaAsset(9L, 8L, PATH, "image/png", 3, 2, 1,
                status, status == 1 ? 2 : null, status == 1 ? 20L : null,
                status == 0 ? LocalDateTime.now().plusHours(1) : null);
    }
}
