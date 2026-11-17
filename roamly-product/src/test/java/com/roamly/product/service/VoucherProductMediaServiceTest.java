package com.roamly.product.service;

import com.roamly.product.client.ProductMediaGateway;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherProductMapper;
import org.junit.jupiter.api.Test;

class VoucherProductMediaServiceTest {

    @Test
    void requiresApprovedProductBeforeReadingPlatformMedia() {
        VoucherProductMapper products = mock(VoucherProductMapper.class);
        ProductMediaGateway media = mock(ProductMediaGateway.class);
        var service = new VoucherProductMediaService(products, media);
        when(products.selectById(3L)).thenReturn(new VoucherProduct().setId(3L).setReviewStatus("PENDING"));

        BusinessException hidden = assertThrows(BusinessException.class, () -> service.content(3L, 7L));

        assertEquals("VOUCHER_MEDIA_NOT_FOUND", hidden.code());
        verify(media, never()).content(3L, 7L);

        when(products.selectById(3L)).thenReturn(new VoucherProduct().setId(3L).setReviewStatus("APPROVED")
                .setSaleStatus("OFF_SALE").setAvailableStock(0));
        when(media.content(3L, 7L)).thenReturn(new ProductMediaGateway.ProductMediaContent(
                new byte[] {1, 2}, "image/png", "cover.png"));

        assertArrayEquals(new byte[] {1, 2}, service.content(3L, 7L).content());
    }
}
