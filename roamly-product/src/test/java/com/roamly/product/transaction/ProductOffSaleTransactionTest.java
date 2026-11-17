package com.roamly.product.transaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProductOffSaleTransactionTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final ProductAuditEventStore audit = mock(ProductAuditEventStore.class);
    private final ProductOffSaleTransaction transaction = new ProductOffSaleTransaction(products, audit);
    private final MerchantAuthority authority =
            new MerchantAuthority("7", "TENANT", "ACTIVE", "10", List.of("merchant:voucher:manage"));

    @Test
    void offSalesApprovedProductAndStoresBoundedFingerprint() {
        VoucherProduct product = approved("ON_SALE", 3);
        String reason = "原".repeat(500);
        when(products.selectOne(any())).thenReturn(product);
        when(products.update(eq(null), any())).thenReturn(1);

        VoucherProduct result = transaction.offSale(
                authority, 10L, 31L, 3, "off-sale-key-31", reason, "request-off-sale");

        assertEquals("OFF_SALE", result.getSaleStatus());
        assertEquals("off-sale-key-31", result.getReviewIdempotencyKey());
        assertEquals(fingerprint(31L, 3, reason), result.getReviewRequestFingerprint());
        assertEquals(64, result.getReviewRequestFingerprint().length());
        assertEquals(4, result.getVersion());
        verify(audit).appendOffSale(authority, result, "request-off-sale", reason);
    }

    @Test
    void acceptsApprovedProductWithoutSaleStatusAndEmptyTrimmedReason() {
        VoucherProduct product = approved(null, 3);
        when(products.selectOne(any())).thenReturn(product);
        when(products.update(eq(null), any())).thenReturn(1);

        VoucherProduct result = transaction.offSale(
                authority, 10L, 31L, 3, "off-sale-key-31", "   ", "request-off-sale");

        assertEquals(fingerprint(31L, 3, ""), result.getReviewRequestFingerprint());
        verify(audit).appendOffSale(authority, result, "request-off-sale", "");
    }

    @Test
    void replaysSameOffSaleWithoutAnotherWriteOrAudit() {
        VoucherProduct product = approved("OFF_SALE", 4)
                .setReviewIdempotencyKey("off-sale-key-31")
                .setReviewRequestFingerprint(fingerprint(31L, 3, "暂停销售"));
        when(products.selectOne(any())).thenReturn(product);

        VoucherProduct result = transaction.offSale(
                authority, 10L, 31L, 3, "off-sale-key-31", "暂停销售", "request-replay");

        assertEquals(product, result);
        verify(products, never()).update(eq(null), any());
        verify(audit, never()).appendOffSale(any(), any(), any(), any());
    }

    @Test
    void rejectsChangedReplayAndInvalidStateBeforeWriting() {
        VoucherProduct offSale = approved("OFF_SALE", 4)
                .setReviewIdempotencyKey("off-sale-key-31")
                .setReviewRequestFingerprint(fingerprint(31L, 3, "暂停销售"));
        when(products.selectOne(any())).thenReturn(offSale);
        assertEquals("VOUCHER_PRODUCT_IDEMPOTENCY_CONFLICT", assertThrows(BusinessException.class,
                () -> transaction.offSale(authority, 10L, 31L, 3,
                        "off-sale-key-31", "变更原因", "request-conflict")).code());

        when(products.selectOne(any())).thenReturn(approved("ENDED", 3));
        assertEquals("VOUCHER_PRODUCT_STATE_CONFLICT", assertThrows(BusinessException.class,
                () -> transaction.offSale(authority, 10L, 31L, 3,
                        "off-sale-key-32", null, "request-state")).code());
        verify(products, never()).update(eq(null), any());
    }

    @Test
    void rejectsStaleVersionAndConditionalUpdateLoss() {
        when(products.selectOne(any())).thenReturn(approved("SCHEDULED", 3));
        assertEquals("VOUCHER_PRODUCT_VERSION_CONFLICT", assertThrows(BusinessException.class,
                () -> transaction.offSale(authority, 10L, 31L, 2,
                        "off-sale-key-31", null, "request-stale")).code());

        when(products.selectOne(any())).thenReturn(approved("SCHEDULED", 3));
        when(products.update(eq(null), any())).thenReturn(0);
        assertEquals("VOUCHER_PRODUCT_VERSION_CONFLICT", assertThrows(BusinessException.class,
                () -> transaction.offSale(authority, 10L, 31L, 3,
                        "off-sale-key-31", null, "request-race")).code());
        verify(audit, never()).appendOffSale(any(), any(), any(), any());
    }

    @Test
    void hidesMissingOrCrossShopProduct() {
        when(products.selectOne(any())).thenReturn(null);
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND", assertThrows(BusinessException.class,
                () -> transaction.offSale(authority, 10L, 31L, 3,
                        "off-sale-key-31", null, "request-missing")).code());
    }

    private VoucherProduct approved(String saleStatus, int version) {
        return new VoucherProduct().setId(31L).setShopId(10L).setProductType("CASH")
                .setReviewStatus("APPROVED").setSaleStatus(saleStatus).setVersion(version);
    }

    private String fingerprint(long productId, int version, String reason) {
        return sha256(sha256(productId + ":" + version) + "|OFF_SALE|" + reason);
    }

    private String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
