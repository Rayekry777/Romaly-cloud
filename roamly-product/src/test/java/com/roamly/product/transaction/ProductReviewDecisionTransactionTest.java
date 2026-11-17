package com.roamly.product.transaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.product.event.ProductAuditEventStore;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProductReviewDecisionTransactionTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final ProductAuditEventStore audits = mock(ProductAuditEventStore.class);
    private final ProductReviewDecisionTransaction transaction =
            new ProductReviewDecisionTransaction(products, audits);
    private final AdminAuthority authority =
            new AdminAuthority("7", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));

    @Test
    void approvesPendingProductWithMonolithNullSaleStatusAndAudit() {
        VoucherProduct product = pending();
        when(products.selectOne(any())).thenReturn(product);
        when(products.update(isNull(), any())).thenReturn(1);
        VoucherProduct committed = transaction.decide(
                authority, 31L, 3, "approval-key-0001", null, "request-approve");
        assertEquals("APPROVED", committed.getReviewStatus());
        assertNull(committed.getSaleStatus());
        assertNull(committed.getRejectionReason());
        assertEquals("APPROVED", committed.getReviewDecision());
        assertEquals("ddc7265bb0c8ceba9e574209315d40c726846d0c02a5caca5c12cf486d8937f4",
                committed.getReviewRequestFingerprint());
        assertEquals(7L, committed.getReviewerAdminId());
        assertEquals(4, committed.getVersion());
        verify(audits).appendReviewDecided(authority, committed, "request-approve", null);
    }

    @Test
    void rejectsPendingProductAndStoresReason() {
        VoucherProduct product = pending();
        when(products.selectOne(any())).thenReturn(product);
        when(products.update(isNull(), any())).thenReturn(1);
        transaction.decide(authority, 31L, 3, "rejection-key-001", "资料不完整", "request-reject");
        assertEquals("REJECTED", product.getReviewStatus());
        assertEquals("资料不完整", product.getRejectionReason());
        assertEquals("REJECTED", product.getReviewDecision());
        assertEquals("35b505e9831d89099779d9a3fd45168da16f6e64107daa9b35355a6d002be523",
                product.getReviewRequestFingerprint());
        verify(audits).appendReviewDecided(authority, product, "request-reject", "资料不完整");
    }

    @Test
    void replaysSameCommittedRequestWithoutAnotherWriteOrAudit() {
        VoucherProduct product = pending();
        when(products.selectOne(any())).thenReturn(product);
        when(products.update(isNull(), any())).thenReturn(1);
        transaction.decide(authority, 31L, 3, "approval-key-0001", null, "request-first");
        VoucherProduct replay = transaction.decide(
                authority, 31L, 3, "approval-key-0001", null, "request-replay");
        assertEquals(product, replay);
        verify(products, org.mockito.Mockito.times(1)).update(isNull(), any());
        verify(audits, org.mockito.Mockito.times(1))
                .appendReviewDecided(authority, product, "request-first", null);
    }

    @Test
    void rejectsMissingStaleAlreadyDecidedAndLostUpdate() {
        when(products.selectOne(any())).thenReturn(null);
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND", failure(0, "key-00000001", null).code());
        VoucherProduct stale = pending();
        when(products.selectOne(any())).thenReturn(stale);
        assertEquals("VOUCHER_REVIEW_VERSION_CONFLICT", failure(2, "key-00000002", null).code());
        VoucherProduct decided = pending().setReviewStatus("REJECTED")
                .setReviewIdempotencyKey("other-key").setReviewRequestFingerprint("other-fingerprint");
        when(products.selectOne(any())).thenReturn(decided);
        assertEquals("VOUCHER_REVIEW_ALREADY_DECIDED", failure(3, "key-00000003", null).code());
        when(products.selectOne(any())).thenReturn(pending());
        when(products.update(isNull(), any())).thenReturn(0);
        assertEquals("VOUCHER_REVIEW_VERSION_CONFLICT", failure(3, "key-00000004", null).code());
        verify(audits, never()).appendReviewDecided(any(), any(), any(), any());
    }

    private BusinessException failure(int version, String key, String reason) {
        return assertThrows(BusinessException.class,
                () -> transaction.decide(authority, 31L, version, key, reason, "request"));
    }

    private VoucherProduct pending() {
        return new VoucherProduct().setId(31L).setShopId(10L)
                .setReviewStatus("PENDING").setSaleStatus("OFF_SALE").setVersion(3);
    }
}
