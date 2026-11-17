package com.roamly.discovery.service;

import com.roamly.discovery.client.ProductDiscoverySnapshotClient;
import com.roamly.discovery.client.MerchantDiscoveryReferenceClient;

import com.roamly.discovery.repository.DiscoveryBootstrapRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.discovery.DiscoveryProductSnapshot;
import com.roamly.api.discovery.DiscoveryShopSnapshot;
import com.roamly.api.discovery.DiscoverySnapshotPage;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class DiscoveryBootstrapServiceTest {
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 5, 16, 0);
    private final MerchantDiscoveryReferenceClient merchant = mock(MerchantDiscoveryReferenceClient.class);
    private final ProductDiscoverySnapshotClient product = mock(ProductDiscoverySnapshotClient.class);
    private final DiscoveryBootstrapRepository repository = mock(DiscoveryBootstrapRepository.class);
    private final DiscoveryBootstrapService service =
            new DiscoveryBootstrapService(merchant, product, repository, 2);

    @Test
    void resumesKeysetCursorAndCompletesEachSourceAfterLastPage() {
        var shopRun = new DiscoveryBootstrapRepository.Run("shop-run", 0, START);
        var productRun = new DiscoveryBootstrapRepository.Run("product-run", 7, START);
        when(repository.open(DiscoveryBootstrapRepository.SHOP_PROJECTION,
                DiscoveryBootstrapRepository.MERCHANT)).thenReturn(shopRun);
        when(repository.open(DiscoveryBootstrapRepository.PRODUCT_PROJECTION,
                DiscoveryBootstrapRepository.PRODUCT)).thenReturn(productRun);
        when(merchant.shops(eq(0L), eq(2), anyString(), anyString())).thenReturn(
                new DiscoverySnapshotPage<>(List.of(shop(1, 1), shop(2, 1)), 2, true));
        when(merchant.shops(eq(2L), eq(2), anyString(), anyString())).thenReturn(
                new DiscoverySnapshotPage<>(List.of(shop(4, 3)), 4, false));
        when(product.products(eq(7L), eq(2), anyString(), anyString())).thenReturn(
                new DiscoverySnapshotPage<>(List.of(product(8, 2)), 8, false));
        when(repository.completeShops(shopRun.advance(2).advance(4))).thenReturn(1);
        when(repository.completeProducts(productRun.advance(8))).thenReturn(2);

        DiscoveryBootstrapService.Summary result = service.calibrate();

        assertEquals(3, result.shops().applied());
        assertEquals(1, result.shops().removed());
        assertEquals(1, result.products().applied());
        assertEquals(2, result.products().removed());
        var order = inOrder(repository);
        order.verify(repository).applyShops(shopRun, List.of(shop(1, 1), shop(2, 1)), 2);
        order.verify(repository).applyShops(shopRun.advance(2), List.of(shop(4, 3)), 4);
        order.verify(repository).completeShops(shopRun.advance(2).advance(4));
        order.verify(repository).applyProducts(productRun, List.of(product(8, 2)), 8);
        order.verify(repository).completeProducts(productRun.advance(8));
    }

    @Test
    void invalidOrNonAdvancingPageNeverMutatesProjection() {
        var run = new DiscoveryBootstrapRepository.Run("shop-run", 5, START);
        when(repository.open(DiscoveryBootstrapRepository.SHOP_PROJECTION,
                DiscoveryBootstrapRepository.MERCHANT)).thenReturn(run);
        when(merchant.shops(eq(5L), eq(2), anyString(), anyString())).thenReturn(
                new DiscoverySnapshotPage<>(List.of(shop(6, 1)), 5, false));

        assertThrows(IllegalStateException.class, service::shops);
        verify(repository, never()).applyShops(eq(run), org.mockito.ArgumentMatchers.anyList(),
                org.mockito.ArgumentMatchers.anyLong());
        verify(repository, never()).completeShops(run);
    }

    @Test
    void sourceFailureLeavesCheckpointRunningForNextInvocationToResume() {
        var run = new DiscoveryBootstrapRepository.Run("shop-run", 9, START);
        when(repository.open(DiscoveryBootstrapRepository.SHOP_PROJECTION,
                DiscoveryBootstrapRepository.MERCHANT)).thenReturn(run);
        when(merchant.shops(eq(9L), eq(2), anyString(), anyString()))
                .thenThrow(new IllegalStateException("merchant unavailable"));

        assertThrows(IllegalStateException.class, service::shops);
        verify(repository, never()).completeShops(run);
    }

    @Test
    void invalidShopBusinessFactsNeverMutateProjection() {
        var run = new DiscoveryBootstrapRepository.Run("shop-run", 0, START);
        var invalid = new DiscoveryShopSnapshot(1, " ", 11, 1, "美食", "咖啡", "330100",
                "330106", "", null, "地址", 120, 30, 50L, -1, 2, 51,
                "09:00-21:00", "ACTIVE", 1, START);
        when(repository.open(DiscoveryBootstrapRepository.SHOP_PROJECTION,
                DiscoveryBootstrapRepository.MERCHANT)).thenReturn(run);
        when(merchant.shops(eq(0L), eq(2), anyString(), anyString())).thenReturn(
                new DiscoverySnapshotPage<>(List.of(invalid), 1, false));

        assertThrows(IllegalStateException.class, service::shops);
        verify(repository, never()).applyShops(eq(run), org.mockito.ArgumentMatchers.anyList(),
                org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void invalidProductStatusNeverMutatesProjection() {
        var run = new DiscoveryBootstrapRepository.Run("product-run", 0, START);
        var invalid = new DiscoveryProductSnapshot(1, 1, "券", null, "CASH", 1000L, 1200L,
                null, 3, 5, " ", null, null, null, 1, START);
        when(repository.open(DiscoveryBootstrapRepository.PRODUCT_PROJECTION,
                DiscoveryBootstrapRepository.PRODUCT)).thenReturn(run);
        when(product.products(eq(0L), eq(2), anyString(), anyString())).thenReturn(
                new DiscoverySnapshotPage<>(List.of(invalid), 1, false));

        assertThrows(IllegalStateException.class, service::products);
        verify(repository, never()).applyProducts(eq(run), org.mockito.ArgumentMatchers.anyList(),
                org.mockito.ArgumentMatchers.anyLong());
    }

    private static DiscoveryShopSnapshot shop(long id, long version) {
        return new DiscoveryShopSnapshot(id, "门店" + id, 11, 1, "美食", "咖啡", "330100",
                "330106", "", null, "地址", 120, 30, 50L, 1, 2, 48, "09:00-21:00",
                "ACTIVE", version, START);
    }

    private static DiscoveryProductSnapshot product(long id, long version) {
        return new DiscoveryProductSnapshot(id, 1, "券", null, "CASH", 1000L, 1200L,
                null, 3, 5, "APPROVED", "ON_SALE", null, null, version, START);
    }
}
