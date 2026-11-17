package com.roamly.product.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class ProductShopApplicabilityServiceTest {
    @Test void readsRawAssociationWithoutExtraProductStatusOrInventoryPredicates() {
        var jdbc = mock(JdbcTemplate.class); var service = new ProductShopApplicabilityService(jdbc);
        when(jdbc.query(eq("SELECT shop_id FROM voucher_product WHERE id=?"), any(RowMapper.class), eq(31L))).thenReturn(List.of("9007199254740993"));
        var response = service.read(31L);
        assertEquals("31", response.productId()); assertEquals("9007199254740993", response.shopId());
        verify(jdbc).query(eq("SELECT shop_id FROM voucher_product WHERE id=?"), any(RowMapper.class), eq(31L));
    }

    @Test void missingProductHasEmptyAssociationWithoutNotFound() {
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class), eq(31L))).thenReturn(List.of());
        var response = new ProductShopApplicabilityService(jdbc).read(31L);
        assertEquals("31", response.productId()); assertNull(response.shopId());
    }
}
