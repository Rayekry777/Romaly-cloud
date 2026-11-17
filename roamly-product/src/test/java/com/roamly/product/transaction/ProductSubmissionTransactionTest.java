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
import com.roamly.product.service.impl.ProductDraftValidator;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProductSubmissionTransactionTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final VoucherPackageItemMapper items = mock(VoucherPackageItemMapper.class);
    private final ProductDraftValidator validator = mock(ProductDraftValidator.class);
    private final ProductAuditEventStore audit = mock(ProductAuditEventStore.class);
    private final ProductSubmissionTransaction transaction =
            new ProductSubmissionTransaction(products, items, validator, audit);
    private final MerchantAuthority authority =
            new MerchantAuthority("7", "TENANT", "ACTIVE", "10", List.of("merchant:voucher:manage"));

    @Test
    void advancesDraftAndAuditInOneCommand() {
        VoucherProduct draft = draft().setTotalStock(20).setAvailableStock(3);
        when(products.selectOne(any())).thenReturn(draft);
        when(items.selectList(any())).thenReturn(List.of());
        when(products.update(eq(null), any())).thenReturn(1);

        VoucherProduct result = transaction.submit(
                authority, 10L, 31L, 0, "submit-key-31", "request-submit");

        assertEquals("PENDING", result.getReviewStatus());
        assertEquals(20, result.getAvailableStock());
        assertEquals(1, result.getVersion());
        verify(validator).validateComplete(eq(draft), any());
        verify(audit).appendSubmitted(authority, draft, "request-submit");
    }

    @Test
    void samePendingCommandReplaysWithoutAnotherWriteOrAudit() {
        VoucherProduct pending = draft().setReviewStatus("PENDING")
                .setSubmissionIdempotencyKey("submit-key-31")
                .setSubmissionRequestFingerprint(fingerprint(31L, 0));
        when(products.selectOne(any())).thenReturn(pending);

        VoucherProduct result = transaction.submit(
                authority, 10L, 31L, 0, "submit-key-31", "request-replay");

        assertEquals(pending, result);
        verify(products, never()).update(eq(null), any());
        verify(audit, never()).appendSubmitted(any(), any(), any());
    }

    @Test
    void pendingCommandWithAnotherKeyKeepsIdempotencyConflict() {
        VoucherProduct pending = draft().setReviewStatus("PENDING")
                .setSubmissionIdempotencyKey("submit-key-31")
                .setSubmissionRequestFingerprint(fingerprint(31L, 0));
        when(products.selectOne(any())).thenReturn(pending);

        BusinessException failure = assertThrows(BusinessException.class,
                () -> transaction.submit(authority, 10L, 31L, 0, "another-key-31", "request-conflict"));

        assertEquals("VOUCHER_PRODUCT_IDEMPOTENCY_CONFLICT", failure.code());
        verify(products, never()).update(eq(null), any());
    }

    private VoucherProduct draft() {
        return new VoucherProduct().setId(31L).setShopId(10L).setProductType("CASH")
                .setReviewStatus("DRAFT").setVersion(0);
    }

    private String fingerprint(long productId, int version) {
        try {
            byte[] value = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((productId + ":" + version).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(value);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
