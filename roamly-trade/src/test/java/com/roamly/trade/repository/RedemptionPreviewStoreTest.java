package com.roamly.trade.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class RedemptionPreviewStoreTest {
    @SuppressWarnings("unchecked")
    @Test
    void parsesAuthorityContextAndDeletesOnlyAfterCallerCommits() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(RedemptionPreviewStore.PREFIX + "token"))
                .thenReturn("81|10|71|QR_CODE");
        var store = new RedemptionPreviewStore(redis);

        var context = store.require("token");
        assertEquals(81L, context.voucherId());
        assertEquals("QR_CODE", context.method());
        store.consume("token");
        verify(redis).delete(RedemptionPreviewStore.PREFIX + "token");
    }

    @SuppressWarnings("unchecked")
    @Test
    void rejectsMissingAndMalformedContexts() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var store = new RedemptionPreviewStore(redis);
        BusinessException missing = assertThrows(BusinessException.class, () -> store.require("missing"));
        assertEquals("REDEMPTION_PREVIEW_EXPIRED", missing.code());
        when(values.get(RedemptionPreviewStore.PREFIX + "bad")).thenReturn("81|10|71|UNKNOWN");
        BusinessException malformed = assertThrows(BusinessException.class, () -> store.require("bad"));
        assertEquals("REDEMPTION_PREVIEW_INVALID", malformed.code());
    }
}
