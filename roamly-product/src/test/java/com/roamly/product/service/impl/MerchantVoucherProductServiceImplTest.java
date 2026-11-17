package com.roamly.product.service.impl;

import com.roamly.product.dto.ProductDraftSnapshot;
import com.roamly.product.transaction.ProductSubmissionTransaction;
import com.roamly.product.transaction.ProductOffSaleTransaction;
import com.roamly.product.transaction.ProductDraftUpdateTransaction;
import com.roamly.product.transaction.ProductDraftTransaction;
import com.roamly.product.transaction.ProductDraftDeletionTransaction;
import com.roamly.product.transaction.ProductCopyTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.dto.MerchantVoucherProductCreateDTO;
import com.roamly.product.dto.MerchantVoucherProductOffSaleDTO;
import com.roamly.product.dto.MerchantVoucherProductUpdateDTO;
import com.roamly.product.dto.MerchantVoucherProductSubmitDTO;
import com.roamly.product.enums.VoucherProductType;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.enums.VoucherSaleStatus;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherPackageItemMapper;
import com.roamly.product.mapper.VoucherProductCashRuleMapper;
import com.roamly.product.mapper.VoucherProductDetailMapper;
import com.roamly.product.mapper.VoucherProductDiscountRuleMapper;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.product.mapper.VoucherProductMultiUseRuleMapper;
import com.roamly.product.mapper.VoucherProductTagMapper;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.platform.BusinessMediaSummary;
import com.roamly.api.platform.VoucherMediaSnapshot;
import com.roamly.api.platform.VoucherMediaBindingSnapshot;
import com.roamly.product.client.ProductMediaGateway;
import com.roamly.product.repository.ProductMediaChangeStore;
import com.roamly.product.repository.ProductDeletionRecoveryStore;
import com.roamly.product.security.ProductMerchantAuthorityService;
import com.roamly.product.client.ProductTradeGateway;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class MerchantVoucherProductServiceImplTest {
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final VoucherPackageItemMapper items = mock(VoucherPackageItemMapper.class);
    private final VoucherProductDetailMapper details = mock(VoucherProductDetailMapper.class);
    private final VoucherProductTagMapper tags = mock(VoucherProductTagMapper.class);
    private final VoucherProductCashRuleMapper cash = mock(VoucherProductCashRuleMapper.class);
    private final VoucherProductDiscountRuleMapper discount = mock(VoucherProductDiscountRuleMapper.class);
    private final VoucherProductMultiUseRuleMapper multi = mock(VoucherProductMultiUseRuleMapper.class);
    private final ProductMerchantAuthorityService authorities = mock(ProductMerchantAuthorityService.class);
    private final ProductMediaGateway media = mock(ProductMediaGateway.class);
    private final ProductDraftTransaction draftTransaction = mock(ProductDraftTransaction.class);
    private final ProductDraftUpdateTransaction draftUpdateTransaction = mock(ProductDraftUpdateTransaction.class);
    private final ProductSubmissionTransaction submissionTransaction = mock(ProductSubmissionTransaction.class);
    private final ProductOffSaleTransaction offSaleTransaction = mock(ProductOffSaleTransaction.class);
    private final ProductDraftDeletionTransaction deletionTransaction = mock(ProductDraftDeletionTransaction.class);
    private final ProductCopyTransaction copyTransaction = mock(ProductCopyTransaction.class);
    private final ProductDraftValidator draftValidator = mock(ProductDraftValidator.class);
    private final ProductMediaChangeStore mediaChanges = mock(ProductMediaChangeStore.class);
    private final ProductDeletionRecoveryStore deletionRecoveries = mock(ProductDeletionRecoveryStore.class);
    private final ProductTradeGateway trade = mock(ProductTradeGateway.class);
    private MerchantVoucherProductServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new MerchantVoucherProductServiceImpl(products, items, details, tags, cash, discount, multi,
                authorities, media, draftTransaction, draftUpdateTransaction, submissionTransaction,
                offSaleTransaction, deletionTransaction, copyTransaction, draftValidator, mediaChanges, deletionRecoveries, trade,
                JsonMapper.builder().findAndAddModules().build());
        when(items.selectList(any())).thenReturn(List.of());
        when(details.selectList(any())).thenReturn(List.of());
        when(tags.selectList(any())).thenReturn(List.of());
        when(media.summaries(anyLong(), any(), anyList()))
                .thenReturn(new VoucherMediaSnapshot(null, List.of()));
    }

    @Test
    void createsTypedZeroStockDraftAndAppendsAuditInTheSameCommand() {
        MerchantAuthority authority = authority("TENANT", "ACTIVE", "10");
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-create-draft");
        VoucherProduct draft = new VoucherProduct().setId(41L).setShopId(10L).setProductType("DISCOUNT")
                .setDetailMediaIdsJson("[]").setMerchantSubsidyAmount(0L).setPlatformDiscountAmount(0L)
                .setTotalStock(0).setAvailableStock(0).setSoldCount(0).setPurchaseLimit(0)
                .setUsageRulesJson("[]").setExcludedDatesJson("[]").setReservationRequired(false)
                .setStackable(false).setRefundAnytime(false).setRefundExpired(false)
                .setReviewStatus("DRAFT").setVersion(0);
        when(draftTransaction.create(authority, 10L, VoucherProductType.DISCOUNT,
                "request-create-draft")).thenReturn(draft);

        var result = service.create(new MerchantVoucherProductCreateDTO(VoucherProductType.DISCOUNT));

        assertEquals("41", result.id());
        assertEquals(VoucherProductType.DISCOUNT, result.productType());
        assertEquals("10", result.shopId());
        assertEquals(0, result.totalStock());
        assertEquals(0, result.availableStock());
        assertEquals(0, result.purchaseLimit());
        assertEquals(VoucherReviewStatus.DRAFT, result.reviewStatus());
        verify(draftTransaction).create(authority, 10L, VoucherProductType.DISCOUNT,
                "request-create-draft");
        verifyNoInteractions(media);
    }

    @Test
    void verifierCannotCreateDraftOrWriteAudit() {
        when(authorities.current()).thenReturn(authority("VERIFIER", "ACTIVE", "10"));

        assertEquals("MERCHANT_FORBIDDEN", assertThrows(BusinessException.class,
                () -> service.create(new MerchantVoucherProductCreateDTO(VoucherProductType.PACKAGE))).code());

        verifyNoInteractions(draftTransaction);
    }

    @Test
    void listsOnlyTheAuthoritativeMerchantShopAndKeepsMerchantFacts() {
        when(authorities.current()).thenReturn(authority("TENANT", "ACTIVE", "10"));
        Page<VoucherProduct> page = new Page<VoucherProduct>(1, 20, 1)
                .setRecords(List.of(product(31L, 10L)));
        when(products.selectPage(any(), any())).thenReturn(page);

        var result = service.list("draft", "cash", " 代金 ", 1, 20);

        assertEquals(1, result.total());
        assertEquals("31", result.items().getFirst().id());
        assertEquals("10", result.items().getFirst().shopId());
        assertEquals("草稿", result.items().getFirst().reviewStatusLabel());
        assertEquals(500L, result.items().getFirst().platformDiscountAmount());
    }

    @Test
    void returnsMediaInProductOrderAndHidesCrossShopProducts() {
        when(authorities.current()).thenReturn(authority("MANAGER", "ACTIVE", "10"));
        VoucherProduct product = product(31L, 10L).setCoverMediaId(91L)
                .setDetailMediaIdsJson("[93,92]");
        when(products.selectById(31L)).thenReturn(product);
        when(media.summaries(31L, "91", List.of("93", "92")))
                .thenReturn(new VoucherMediaSnapshot(summary("91", "VOUCHER_COVER"),
                        List.of(summary("93", "VOUCHER_DETAIL"), summary("92", "VOUCHER_DETAIL"))));

        var result = service.get(31L);

        assertEquals("91", result.coverMedia().id());
        assertEquals(List.of("93", "92"), result.detailMedia().stream().map(value -> value.id()).toList());
        when(products.selectById(32L)).thenReturn(product(32L, 11L));
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND",
                assertThrows(BusinessException.class, () -> service.get(32L)).code());
    }

    @Test
    void rejectsInactiveAndVerifierAccountsBeforeReadingProductData() {
        when(authorities.current()).thenReturn(authority("TENANT", "DISABLED", "10"));
        assertEquals("MERCHANT_ACTIVATION_REQUIRED",
                assertThrows(BusinessException.class, () -> service.get(31L)).code());
        when(authorities.current()).thenReturn(authority("VERIFIER", "ACTIVE", "10"));
        assertEquals("MERCHANT_FORBIDDEN",
                assertThrows(BusinessException.class, () -> service.get(31L)).code());
        verify(products, never()).selectById(anyLong());
    }

    @Test
    void rejectsInvalidFiltersAndPageBounds() {
        when(authorities.current()).thenReturn(authority("TENANT", "ACTIVE", "10"));
        assertEquals("INVALID_ARGUMENT", assertThrows(BusinessException.class,
                () -> service.list("unknown", null, null, 1, 20)).code());
        assertEquals("INVALID_PAGE", assertThrows(BusinessException.class,
                () -> service.list(null, null, null, 0, 20)).code());
    }

    @Test
    void updatesLocalFactsBetweenMediaPrepareAndCommit() {
        MerchantAuthority authority = authority("TENANT", "ACTIVE", "10");
        MerchantVoucherProductUpdateDTO request = updateRequest();
        VoucherProduct before = product(31L, 10L);
        VoucherProduct after = product(31L, 10L).setVersion(1).setTitle("新标题");
        ProductDraftSnapshot snapshot = snapshot();
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-update");
        when(products.selectById(31L)).thenReturn(before, after);
        when(mediaChanges.find(31L, 0)).thenReturn(Optional.empty());
        when(draftValidator.validate(before, request)).thenReturn(snapshot);
        when(media.prepare(any(), any(), anyLong(), any(), anyList()))
                .thenReturn(new VoucherMediaBindingSnapshot("31", "operation", "PREPARED", null, List.of()));
        when(draftUpdateTransaction.update(any(), anyLong(), anyLong(), any(Integer.class),
                any(), any(), any(), any())).thenReturn(after);
        when(media.commit(any(), anyLong()))
                .thenReturn(new VoucherMediaBindingSnapshot("31", "operation", "COMMITTED", null, List.of()));

        var result = service.update(31L, request);

        assertEquals(1, result.version());
        assertEquals("新标题", result.title());
        verify(media).prepare(any(), org.mockito.ArgumentMatchers.eq("7"),
                org.mockito.ArgumentMatchers.eq(31L), any(), anyList());
        verify(draftUpdateTransaction).update(org.mockito.ArgumentMatchers.eq(authority),
                org.mockito.ArgumentMatchers.eq(10L), org.mockito.ArgumentMatchers.eq(31L),
                org.mockito.ArgumentMatchers.eq(0), org.mockito.ArgumentMatchers.eq(snapshot), any(), any(),
                org.mockito.ArgumentMatchers.eq("request-update"));
        verify(media).commit(any(), org.mockito.ArgumentMatchers.eq(31L));
        verify(mediaChanges).markCommitted(31L, 0);
    }

    @Test
    void completedUpdateReplayKeepsMonolithVersionConflict() {
        MerchantAuthority authority = authority("TENANT", "ACTIVE", "10");
        MerchantVoucherProductUpdateDTO request = updateRequest();
        VoucherProduct current = product(31L, 10L).setVersion(1);
        when(authorities.current()).thenReturn(authority);
        when(products.selectById(31L)).thenReturn(current);
        when(mediaChanges.find(31L, 0)).thenReturn(Optional.of(
                new ProductMediaChangeStore.RecoveryRecord("different-until-computed",
                        new ProductMediaChangeStore.RecoveryPayload("31", 0, "operation", "7", true), true)));

        assertEquals("VOUCHER_PRODUCT_VERSION_CONFLICT", assertThrows(BusinessException.class,
                () -> service.update(31L, request)).code());
        verifyNoInteractions(draftUpdateTransaction);
    }

    @Test
    void deletesNeverSubmittedDraftAfterTradeAndMediaAuthorityChecks() {
        MerchantAuthority authority = authority("TENANT", "ACTIVE", "10");
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-delete");
        when(products.selectById(31L)).thenReturn(product(31L, 10L));
        when(trade.hasOrders(31L)).thenReturn(false);
        when(media.prepare("voucher-delete-31", "7", 31L, null, List.of()))
                .thenReturn(new VoucherMediaBindingSnapshot(
                        "31", "voucher-delete-31", "PREPARED", null, List.of()));
        when(media.commit("voucher-delete-31", 31L)).thenReturn(new VoucherMediaBindingSnapshot(
                "31", "voucher-delete-31", "COMMITTED", null, List.of()));

        service.delete(31L);

        verify(deletionTransaction).delete(
                authority, 10L, 31L, "voucher-delete-31", "request-delete");
        verify(deletionRecoveries).remove(31L);
    }

    @Test
    void rejectsDraftWithOrdersBeforePreparingMedia() {
        when(authorities.current()).thenReturn(authority("TENANT", "ACTIVE", "10"));
        when(products.selectById(31L)).thenReturn(product(31L, 10L));
        when(trade.hasOrders(31L)).thenReturn(true);

        assertEquals("VOUCHER_PRODUCT_HAS_ORDERS",
                assertThrows(BusinessException.class, () -> service.delete(31L)).code());

        verifyNoInteractions(deletionTransaction);
        verify(media, never()).prepare(any(), any(), anyLong(), any(), anyList());
    }

    @Test
    void copiesAnyOwnedProductWithIndependentMediaAndResetLifecycle() {
        MerchantAuthority authority = authority("TENANT", "ACTIVE", "10");
        VoucherProduct source = product(31L, 10L).setCoverMediaId(91L)
                .setDetailMediaIdsJson("[92]").setReviewStatus("APPROVED").setSaleStatus("ON_SALE")
                .setVersion(4).setSoldCount(8).setPlatformDiscountAmount(500L);
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-copy");
        when(products.selectById(31L)).thenReturn(source);
        when(media.copy(any(), org.mockito.ArgumentMatchers.eq("7"),
                org.mockito.ArgumentMatchers.eq(31L), anyLong(),
                org.mockito.ArgumentMatchers.eq("91"), org.mockito.ArgumentMatchers.eq(List.of("92"))))
                .thenAnswer(invocation -> {
                    Long target = invocation.getArgument(3);
                    return new VoucherMediaBindingSnapshot(target.toString(), invocation.getArgument(0),
                            "PREPARED", summary("191", "VOUCHER_COVER"),
                            List.of(summary("192", "VOUCHER_DETAIL")));
                });
        when(copyTransaction.copy(org.mockito.ArgumentMatchers.eq(authority),
                org.mockito.ArgumentMatchers.eq(10L), org.mockito.ArgumentMatchers.eq(31L),
                org.mockito.ArgumentMatchers.eq(4), anyLong(), org.mockito.ArgumentMatchers.eq(191L),
                org.mockito.ArgumentMatchers.eq(List.of(192L)), org.mockito.ArgumentMatchers.eq("request-copy")))
                .thenAnswer(invocation -> new VoucherProduct().setId(invocation.getArgument(4))
                        .setShopId(10L).setProductType("CASH").setTitle("代金券（副本）")
                        .setCoverMediaId(191L).setDetailMediaIdsJson("[192]").setPriceAmount(4200L)
                        .setMarketAmount(5000L).setMerchantSubsidyAmount(100L).setPlatformDiscountAmount(0L)
                        .setFaceValueAmount(5000L).setMinimumSpendAmount(5000L).setTotalStock(100)
                        .setAvailableStock(100).setSoldCount(0).setPurchaseLimit(1).setUsageRulesJson("[]")
                        .setExcludedDatesJson("[]").setReservationRequired(false).setStackable(false)
                        .setRefundAnytime(true).setRefundExpired(true).setReviewStatus("DRAFT").setVersion(0));
        when(media.commit(any(), anyLong())).thenAnswer(invocation -> new VoucherMediaBindingSnapshot(
                invocation.getArgument(1).toString(), invocation.getArgument(0), "COMMITTED",
                summary("191", "VOUCHER_COVER"), List.of(summary("192", "VOUCHER_DETAIL"))));
        when(media.summaries(anyLong(), org.mockito.ArgumentMatchers.eq("191"),
                org.mockito.ArgumentMatchers.eq(List.of("192"))))
                .thenReturn(new VoucherMediaSnapshot(summary("191", "VOUCHER_COVER"),
                        List.of(summary("192", "VOUCHER_DETAIL"))));

        var result = service.copy(31L);

        assertEquals("代金券（副本）", result.title());
        assertEquals(VoucherReviewStatus.DRAFT, result.reviewStatus());
        assertEquals(0L, result.platformDiscountAmount());
        assertEquals("191", result.coverMediaId());
        org.mockito.ArgumentCaptor<Long> target = org.mockito.ArgumentCaptor.forClass(Long.class);
        verify(copyTransaction).copy(org.mockito.ArgumentMatchers.eq(authority),
                org.mockito.ArgumentMatchers.eq(10L), org.mockito.ArgumentMatchers.eq(31L),
                org.mockito.ArgumentMatchers.eq(4), target.capture(), org.mockito.ArgumentMatchers.eq(191L),
                org.mockito.ArgumentMatchers.eq(List.of(192L)), org.mockito.ArgumentMatchers.eq("request-copy"));
        verify(media).commit("voucher-copy-" + target.getValue(), target.getValue());
    }

    @Test
    void resumesCommittedDeletionBeforeReadingRemovedProduct() throws Exception {
        MerchantAuthority authority = authority("TENANT", "ACTIVE", "10");
        var payload = new ProductDeletionRecoveryStore.RecoveryPayload(
                "31", "10", "7", "voucher-delete-31");
        String fingerprint = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest("31:10:7".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        when(authorities.current()).thenReturn(authority);
        when(deletionRecoveries.find(31L)).thenReturn(Optional.of(
                new ProductDeletionRecoveryStore.RecoveryRecord(fingerprint, payload)));
        when(media.commit("voucher-delete-31", 31L)).thenReturn(new VoucherMediaBindingSnapshot(
                "31", "voucher-delete-31", "COMMITTED", null, List.of()));

        service.delete(31L);

        verify(deletionRecoveries).remove(31L);
        verify(products, never()).selectById(anyLong());
        verifyNoInteractions(trade, deletionTransaction);
    }

    @Test
    void submitsThroughTheLocalTransactionAndReturnsPendingFact() {
        MerchantAuthority authority = authority("TENANT", "ACTIVE", "10");
        VoucherProduct pending = product(31L, 10L).setReviewStatus("PENDING").setVersion(1)
                .setSubmissionIdempotencyKey("submit-key-31");
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-submit");
        when(submissionTransaction.submit(authority, 10L, 31L, 0, "submit-key-31", "request-submit"))
                .thenReturn(pending);

        var result = service.submit(31L, "submit-key-31", new MerchantVoucherProductSubmitDTO(0));

        assertEquals(VoucherReviewStatus.PENDING, result.reviewStatus());
        assertEquals(1, result.version());
        verify(submissionTransaction).submit(authority, 10L, 31L, 0, "submit-key-31", "request-submit");
    }

    @Test
    void offSalesThroughTheLocalTransactionAndReturnsCommittedFact() {
        MerchantAuthority authority = authority("MANAGER", "ACTIVE", "10");
        VoucherProduct offSale = product(31L, 10L).setReviewStatus("APPROVED")
                .setSaleStatus("OFF_SALE").setVersion(4);
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-off-sale");
        when(offSaleTransaction.offSale(authority, 10L, 31L, 3,
                "off-sale-key-31", "  暂停销售  ", "request-off-sale")).thenReturn(offSale);

        var result = service.offSale(31L, "off-sale-key-31",
                new MerchantVoucherProductOffSaleDTO(3, "  暂停销售  "));

        assertEquals(VoucherSaleStatus.OFF_SALE, result.saleStatus());
        assertEquals(4, result.version());
        verify(offSaleTransaction).offSale(authority, 10L, 31L, 3,
                "off-sale-key-31", "  暂停销售  ", "request-off-sale");
    }

    private MerchantAuthority authority(String role, String status, String shopId) {
        return new MerchantAuthority("7", role, status, shopId, List.of("merchant:voucher:manage"));
    }

    private VoucherProduct product(long id, long shopId) {
        return new VoucherProduct().setId(id).setShopId(shopId).setProductType("CASH")
                .setTitle("代金券").setDetailMediaIdsJson("[]").setPriceAmount(4200L)
                .setMarketAmount(5000L).setMerchantSubsidyAmount(100L).setPlatformDiscountAmount(500L)
                .setFaceValueAmount(5000L).setMinimumSpendAmount(5000L).setTotalStock(100)
                .setAvailableStock(100).setSoldCount(0).setPurchaseLimit(1).setUsageRulesJson("[]")
                .setExcludedDatesJson("[]").setReservationRequired(false).setStackable(false)
                .setRefundAnytime(true).setRefundExpired(true).setReviewStatus("DRAFT").setVersion(0);
    }

    private BusinessMediaSummary summary(String id, String purpose) {
        return new BusinessMediaSummary(id, purpose, purpose, id + ".png", "image/png", 2, 320, 320,
                "/v1/merchant/business-media/images/" + id + "/content", null);
    }

    private MerchantVoucherProductUpdateDTO updateRequest() {
        return new MerchantVoucherProductUpdateDTO(0, "新标题", null, null, List.of(),
                4200L, 5000L, 100L, 5000L, 5000L, null, 100, 1,
                null, null, null, null, null, null, List.of(), List.of(), false, null,
                false, true, true, List.of(), List.of(), List.of(), null, null, null);
    }

    private ProductDraftSnapshot snapshot() {
        return new ProductDraftSnapshot("新标题", null, null, List.of(), 4200L, 5000L,
                100L, 500L, 5000L, 5000L, null, 100, 1, null, null, null,
                null, null, null, List.of(), List.of(), false, null, false, true, true,
                List.of(), List.of(), List.of(), null, null, null);
    }
}
