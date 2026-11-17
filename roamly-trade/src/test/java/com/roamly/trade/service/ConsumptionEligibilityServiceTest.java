package com.roamly.trade.service;

import com.roamly.trade.mapper.ConsumptionEligibilityMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;

class ConsumptionEligibilityServiceTest {
    @Test void returnsLatestRedeemedVoucherAsString() {
        var mapper=mock(ConsumptionEligibilityMapper.class);when(mapper.latestRedeemedVoucherId(7L,9L)).thenReturn(123L);
        var result=new ConsumptionEligibilityService(mapper).query(7L,9L);
        assertTrue(result.eligible());assertEquals("123",result.latestRedeemedVoucherId());
    }
    @Test void returnsIneligibleWithoutLeakingOtherFacts() {
        var mapper=mock(ConsumptionEligibilityMapper.class);when(mapper.latestRedeemedVoucherId(7L,9L)).thenReturn(null);
        var result=new ConsumptionEligibilityService(mapper).query(7L,9L);
        assertFalse(result.eligible());assertNull(result.latestRedeemedVoucherId());
    }
}
