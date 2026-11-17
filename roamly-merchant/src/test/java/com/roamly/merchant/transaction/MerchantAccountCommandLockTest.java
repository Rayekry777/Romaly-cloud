package com.roamly.merchant.transaction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.exception.BusinessException;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class MerchantAccountCommandLockTest {
    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private MerchantAccountCommandLock lock;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        lock = new MerchantAccountCommandLock(redis);
    }

    @Test
    void acquiredLockRunsActionAndUsesCompareDeleteRelease() {
        when(values.setIfAbsent(eq("roamly:merchant:account-command-lock:8"), anyString(),
                eq(Duration.ofSeconds(20)))).thenReturn(true);

        assertEquals("done", lock.execute(8L, () -> "done"));

        verify(redis).execute(any(), eq(java.util.List.of("roamly:merchant:account-command-lock:8")),
                anyString());
    }

    @Test
    void redisFailureFailsClosedWithoutRunningOrReleasing() {
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("unavailable"));
        Runnable action = mock(Runnable.class);

        BusinessException error = assertThrows(BusinessException.class,
                () -> lock.execute(8L, () -> { action.run(); return null; }));

        assertEquals(503, error.status());
        assertEquals("MERCHANT_AUTH_SERVICE_UNAVAILABLE", error.code());
        verifyNoInteractions(action);
        verify(redis, never()).execute(any(), anyList(), anyString());
    }
}
