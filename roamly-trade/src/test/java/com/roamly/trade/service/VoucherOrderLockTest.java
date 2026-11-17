package com.roamly.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

class VoucherOrderLockTest {
    private final RedissonClient redisson = mock(RedissonClient.class);
    private final RLock lock = mock(RLock.class);
    private final VoucherOrderLock coordinator = new VoucherOrderLock(redisson, Duration.ofSeconds(1));

    @Test
    void releasesOwnedLockAfterSuccessfulAction() throws Exception {
        when(redisson.getLock("roamly:lock:voucher-order:7:31")).thenReturn(lock);
        when(lock.tryLock(1000, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);
        assertEquals("ok", coordinator.execute(7L, 31L, () -> "ok"));
        verify(lock).unlock();
    }

    @Test
    void busyAndRedisFailureUseStableErrors() throws Exception {
        when(redisson.getLock("roamly:lock:voucher-order:7:31")).thenReturn(lock);
        when(lock.tryLock(1000, TimeUnit.MILLISECONDS)).thenReturn(false);
        BusinessException busy = assertThrows(BusinessException.class,
                () -> coordinator.execute(7L, 31L, () -> "unused"));
        assertEquals("ORDER_REQUEST_BUSY", busy.code());

        when(lock.tryLock(1000, TimeUnit.MILLISECONDS)).thenThrow(new IllegalStateException("offline"));
        BusinessException unavailable = assertThrows(BusinessException.class,
                () -> coordinator.execute(7L, 31L, () -> "unused"));
        assertEquals("ORDER_COORDINATION_UNAVAILABLE", unavailable.code());
    }
}
