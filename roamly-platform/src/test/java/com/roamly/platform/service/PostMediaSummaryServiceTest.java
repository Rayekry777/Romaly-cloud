package com.roamly.platform.service;

import com.roamly.platform.entity.ConsumerMediaAsset;
import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.ConsumerMediaRepository;
import com.roamly.platform.storage.ConsumerImageInspector;
import com.roamly.platform.storage.ObjectStoragePort;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.platform.PostMediaQuery;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class PostMediaSummaryServiceTest {
    private ConsumerMediaRepository repository;
    private ConsumerMediaService service;

    @BeforeEach
    void setUp() {
        repository = mock(ConsumerMediaRepository.class);
        service = new ConsumerMediaService(repository, new ConsumerImageInspector(), mock(ObjectStoragePort.class),
                Clock.systemUTC(), mock(JdbcTemplate.class), mock(PlatformTransactionManager.class), 24);
    }

    @Test
    void preservesRequestedOrderAndSkipsMissingHistoricalReference() {
        var values = new LinkedHashMap<Long, ConsumerMediaAsset>();
        values.put(9L, asset(9L, "/media/user/post/7/b.png"));
        values.put(8L, asset(8L, "/media/user/post/7/a.png"));
        when(repository.findAll(List.of(9L, 99L, 8L), false)).thenReturn(Map.copyOf(values));

        var result = service.postSummaries(new PostMediaQuery(List.of("9", "99", "8")));

        assertEquals(List.of("9", "8"), result.stream().map(item -> item.id()).toList());
        assertEquals("/media/user/post/7/b.png", result.getFirst().path());
        verify(repository).findAll(List.of(9L, 99L, 8L), false);
    }

    @Test
    void rejectsInvalidAndDuplicateIdentifiers() {
        BusinessException invalid = assertThrows(BusinessException.class,
                () -> service.postSummaries(new PostMediaQuery(List.of("0"))));
        assertEquals("INVALID_ID", invalid.code());
        BusinessException duplicate = assertThrows(BusinessException.class,
                () -> service.postSummaries(new PostMediaQuery(List.of("8", "8"))));
        assertEquals("INVALID_ARGUMENT", duplicate.code());
    }

    private ConsumerMediaAsset asset(Long id, String path) {
        return new ConsumerMediaAsset(id, 7L, path, "image/png", 12, 320, 240,
                1, 1, 21L, null);
    }
}
