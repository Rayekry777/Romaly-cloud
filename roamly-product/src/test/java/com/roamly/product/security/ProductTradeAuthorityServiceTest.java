package com.roamly.product.security;

import com.roamly.product.event.ProductAuditEventStore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.mapper.VoucherProductMapper;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.util.function.Supplier;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.apache.seata.core.context.RootContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ProductTradeAuthorityServiceTest {
    @Test void batchPresentationIsMinimalAndAllowsOffSaleOrMissingProducts() {
        var item = product().setSaleStatus("OFF_SALE").setCoverMediaId(77L);
        when(products.selectList(org.mockito.ArgumentMatchers.any(com.baomidou.mybatisplus.core.conditions.Wrapper.class)))
                .thenReturn(java.util.List.of(item));
        var result = service.orderPresentations("31-32");
        assertEquals(1, result.size());
        assertEquals("31", result.getFirst().productId());
        assertEquals("代金券", result.getFirst().productTypeLabel());
        assertEquals("/v1/voucher-products/31/media/77/content", result.getFirst().cover());
        assertEquals("INVALID_PRODUCT_IDS", assertThrows(BusinessException.class,
                () -> service.orderPresentations("31,32")).code());
        assertEquals("INVALID_PRODUCT_IDS", assertThrows(BusinessException.class,
                () -> service.orderPresentations("9223372036854775808")).code());
    }
    private final VoucherProductMapper products = mock(VoucherProductMapper.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private final ProductAuditEventStore events = mock(ProductAuditEventStore.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final ProductTradeAuthorityService service =
            new ProductTradeAuthorityService(products, commands, json, events);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void executeActionInsideDeduplicationBoundary() {
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> ((Supplier<JsonNode>) invocation.getArgument(4)).get());
    }

    @Test
    void explicitlySelectsTheProductionConstructorForSpring() {
        long annotated = Arrays.stream(ProductTradeAuthorityService.class.getDeclaredConstructors())
                .filter(value -> value.isAnnotationPresent(
                        org.springframework.beans.factory.annotation.Autowired.class)).count();
        assertEquals(1, annotated);
    }

    @Test void orderSummaryRetainsUnpublishedProductWithoutWritingOrPriceRecalculation() {
        var product = product().setSaleStatus("OFF_SALE").setReviewStatus("DRAFT")
                .setSubTitle("当前副标题").setMarketAmount(900L).setAvailableStock(0).setCoverMediaId(77L);
        when(products.findTradeSnapshot(31L)).thenReturn(product);
        var result = service.orderSummary(31L);
        assertEquals("OFF_SALE", result.status());
        assertEquals(0, result.stock());
        assertEquals(900L, result.originalAmount());
        assertEquals("当前副标题", result.subtitle());
        assertEquals("/v1/voucher-products/31/media/77/content", result.cover());
        assertEquals("购买后 30 天内有效", result.validityText());
        assertEquals("代金券", result.productTypeLabel());
        assertEquals(com.roamly.product.utils.converter.VoucherProductPresentation.usageRules(product), result.usageRules());
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND", assertThrows(BusinessException.class,
                () -> service.orderSummary(99L)).code());
        org.mockito.Mockito.verifyNoInteractions(commands);
    }

    @Test
    void returnsRawPurchaseFactsWithoutRecomputingShopAvailability() {
        when(products.findTradeSnapshot(31L)).thenReturn(product());
        var result = service.snapshot(31L);
        assertEquals("31", result.productId());
        assertEquals("10", result.shopId());
        assertEquals(500L, result.priceAmount());
        assertEquals("ON_SALE", result.saleStatus());
    }

    @Test
    void returnsProductOwnedRedemptionPresentationWithoutSaleStateGate() {
        VoucherProduct product = product().setSaleStatus("OFF_SALE")
                .setFaceValueAmount(1000L).setMinimumSpendAmount(2500L)
                .setReservationRequired(true).setReservationNotice("提前一天")
                .setStackable(false).setRefundAnytime(true).setRefundExpired(false);
        when(products.findTradeSnapshot(31L)).thenReturn(product);

        var result = service.redemptionSnapshot(31L);

        assertEquals("OFF_SALE", product.getSaleStatus());
        assertEquals("代金券", result.productTypeLabel());
        assertEquals("面值 10.00 元，最低消费 25.00 元", result.benefitText());
        assertEquals("购买后 30 天内有效", result.validityText());
        assertEquals("请在商户设置的可用日期和时段内使用；需提前预约（提前一天）；不可与店内优惠叠加；支持随时退",
                result.usageRules());
    }

    @Test
    void reservesRestoresAndConfirmsThroughDistinctIdempotentCommands() {
        when(products.reserveStock(31L, 2, null)).thenReturn(1);
        when(products.restoreStock(31L, 2)).thenReturn(1);
        when(products.confirmSold(31L, 2)).thenReturn(1);
        when(products.findTradeSnapshot(31L)).thenReturn(product());
        var command = new ProductQuantityCommand(2);

        RootContext.bind("seata-xid-product-41");
        try {
            assertEquals("31", service.reserve("roamly-trade", "reserve-order-1", 31L, command).productId());
            service.restore("roamly-trade", "restore-order-1", 31L, command);
            service.confirmSold("roamly-trade", "sold-order-1", 31L, command);
        } finally {
            RootContext.unbind();
        }

        verify(commands).execute(org.mockito.ArgumentMatchers.eq("roamly-trade"),
                org.mockito.ArgumentMatchers.eq("PRODUCT_STOCK_RESERVE"),
                org.mockito.ArgumentMatchers.eq("reserve-order-1"), anyString(), any());
        verify(commands).execute(org.mockito.ArgumentMatchers.eq("roamly-trade"),
                org.mockito.ArgumentMatchers.eq("PRODUCT_STOCK_RESTORE"),
                org.mockito.ArgumentMatchers.eq("restore-order-1"), anyString(), any());
        verify(commands).execute(org.mockito.ArgumentMatchers.eq("roamly-trade"),
                org.mockito.ArgumentMatchers.eq("PRODUCT_SOLD_CONFIRM"),
                org.mockito.ArgumentMatchers.eq("sold-order-1"), anyString(), any());
        verify(events, org.mockito.Mockito.times(3)).appendDiscoveryChanged(any(),
                org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.eq("seata-xid-product-41"));
    }

    @Test
    void forwardsExpectedVersionToConditionalStockReservation() {
        when(products.reserveStock(31L, 2, 4)).thenReturn(1);
        when(products.findTradeSnapshot(31L)).thenReturn(product());

        service.reserve("roamly-trade", "reserve-order-version-1", 31L,
                new ProductQuantityCommand(2, 4));

        verify(products).reserveStock(31L, 2, 4);
    }

    @Test
    void distinguishesMissingProductFromUnavailableStock() {
        when(products.reserveStock(31L, 2, null)).thenReturn(0);
        when(products.findTradeSnapshot(31L)).thenReturn(null);
        BusinessException missing = assertThrows(BusinessException.class,
                () -> service.reserve("roamly-trade", "reserve-order-1", 31L,
                        new ProductQuantityCommand(2)));
        assertEquals("VOUCHER_PRODUCT_NOT_FOUND", missing.code());

        when(products.findTradeSnapshot(31L)).thenReturn(product().setSaleStatus("OFF_SALE"));
        BusinessException unavailable = assertThrows(BusinessException.class,
                () -> service.reserve("roamly-trade", "reserve-order-2", 31L,
                        new ProductQuantityCommand(2)));
        assertEquals("VOUCHER_OUT_OF_STOCK", unavailable.code());
    }

    @Test
    void translatesChangedReplayIntoStableConflict() {
        doThrow(new JdbcCommandDeduplication.FingerprintConflict()).when(commands)
                .execute(anyString(), anyString(), anyString(), anyString(), any());
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> service.restore("roamly-trade", "restore-order-1", 31L,
                        new ProductQuantityCommand(1)));
        assertEquals("PRODUCT_COMMAND_IDEMPOTENCY_CONFLICT", conflict.code());
    }

    private VoucherProduct product() {
        return new VoucherProduct().setId(31L).setShopId(10L).setProductType("CASH")
                .setTitle("双人餐").setPriceAmount(500L).setMerchantSubsidyAmount(20L)
                .setPlatformDiscountAmount(30L).setTotalUseCount(1).setPurchaseLimit(3)
                .setAvailableStock(8).setSoldCount(2).setReviewStatus("APPROVED")
                .setSaleStatus("ON_SALE").setValidityType("RELATIVE").setValidDays(30).setVersion(4);
    }
}
