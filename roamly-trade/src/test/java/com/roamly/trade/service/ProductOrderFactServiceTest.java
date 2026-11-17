package com.roamly.trade.service;

import com.roamly.trade.mapper.ProductOrderFactMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

class ProductOrderFactServiceTest {
    @Test
    void returnsOnlyProductIdAndOrderExistence() {
        ProductOrderFactMapper orders = mock(ProductOrderFactMapper.class);
        when(orders.existsByProductId(9007199254740993L)).thenReturn(true);

        var result = new ProductOrderFactService(orders).query(9007199254740993L);

        assertEquals("9007199254740993", result.productId());
        assertTrue(result.hasOrders());
        assertFalse(new ProductOrderFactService(orders).query(31L).hasOrders());
    }
}
