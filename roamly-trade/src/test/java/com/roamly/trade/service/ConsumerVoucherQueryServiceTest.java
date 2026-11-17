package com.roamly.trade.service;

import com.roamly.trade.repository.ConsumerVoucherQueryRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.result.PageResult;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.product.ProductOrderSummary;
import com.roamly.api.merchant.ShopOrderSummary;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 券包身份、过期提交顺序、状态语义及当前展示边界。 */
class ConsumerVoucherQueryServiceTest {
    private final TradeAuthorityGateway gateway = mock(TradeAuthorityGateway.class);
    private final ConsumerVoucherQueryRepository repository = mock(ConsumerVoucherQueryRepository.class);
    private final ConsumerVoucherQueryService service = new ConsumerVoucherQueryService(gateway, repository);

    @BeforeEach void consumer() {
        var user = mock(ConsumerSummary.class); when(user.id()).thenReturn("7");
        doReturn(user).when(gateway).requireConsumer();
    }

    @Test void rejectedIdentityAndInvalidPaginationNeverExpireVouchers() {
        when(gateway.requireConsumer()).thenThrow(new BusinessException(401, "UNAUTHORIZED", "denied"));
        assertThrows(BusinessException.class, () -> service.get(1L));
        assertThrows(BusinessException.class, () -> service.list(null, 1, 10));
        verifyNoInteractions(repository); consumer();
        for (int[] page : new int[][]{{0, 10}, {1, 0}, {1, 101}})
            assertEquals("INVALID_PAGE", assertThrows(BusinessException.class,
                    () -> service.list(null, page[0], page[1])).code());
        verifyNoInteractions(repository);
    }

    @Test void invalidNonblankStatusStillExpiresButDoesNotQueryOwners() {
        for (String status : new String[]{" UNUSED ", "unknown"}) {
            assertEquals("INVALID_STATUS", assertThrows(BusinessException.class, () -> service.list(status, 1, 10)).code());
        }
        verify(repository, times(2)).expire(7L); verifyNoMoreInteractions(repository);
        verify(gateway, never()).orderProduct(anyLong());
    }

    @Test void blankAndLowercaseFiltersKeepSixOriginalStatesAndMetadata() {
        for (String value : new String[]{"unused", "partially_used", "used", "expired", "refunding", "refunded", "   "}) {
            String state = value.isBlank() ? null : value.toUpperCase(java.util.Locale.ROOT);
            when(repository.list(7L, state, 3, 2)).thenReturn(new PageResult<>(List.of(), 3, 2, 4));
            var page = service.list(value, 3, 2);
            assertEquals(4, page.total()); assertEquals(3, page.page()); assertEquals(2, page.size());
            var order = inOrder(repository);
            order.verify(repository).expire(7L); order.verify(repository).list(7L, state, 3, 2);
            clearInvocations(repository);
        }
    }

    @Test void missingAndForeignDetailsRefreshOwnVouchersBeforeHidden404() {
        assertEquals("USER_VOUCHER_NOT_FOUND", assertThrows(BusinessException.class, () -> service.get(9L)).code());
        var order = inOrder(repository); order.verify(repository).expire(7L); order.verify(repository).find(9L, 7L);
        verify(gateway, never()).orderShop(anyLong()); verify(gateway, never()).orderProduct(anyLong());
    }

    @Test void currentPresentationPreservesPrivateFactsAndIsCachedOnlyWithinRequest() {
        when(repository.list(7L, null, 1, 10)).thenReturn(new PageResult<>(List.of(row("9", "2", "3"), row("8", "2", "3")), 1, 10, 2));
        when(gateway.orderShop(3L)).thenReturn(new ShopOrderSummary("3", "停用门店", "4", "", "地址", 0));
        when(gateway.orderProduct(2L)).thenReturn(new ProductOrderSummary("2", "3", "当前商品", null,
                9000L, 10000L, 0, 5, 1, "CASH", "OFF_SALE", null, null, null, null, "规则", null));
        var page = service.list(null, 1, 10);
        assertEquals(List.of("9", "8"), page.items().stream().map(com.roamly.trade.vo.UserVoucherVO::id).toList());
        var view = page.items().getFirst();
        assertEquals("code9", view.voucherCode()); assertEquals("1", view.orderId());
        assertEquals("PARTIALLY_USED", view.status()); assertEquals(LocalDateTime.of(2020, 1, 1, 0, 0), view.expireTime());
        assertEquals("当前商品", view.productTitle()); assertEquals("规则", view.usageRules()); assertEquals("", view.shop().cover());
        verify(gateway).orderShop(3L); verify(gateway).orderProduct(2L);
        service.list(null, 1, 10); verify(gateway, times(2)).orderShop(3L); verify(gateway, times(2)).orderProduct(2L);
    }

    @Test void nullAndExplicitlyMissingAssociationsDoNotInventViewsOrRepeatOwnerCalls() {
        when(repository.list(7L, null, 1, 10)).thenReturn(new PageResult<>(
                List.of(row("9", "2", "3"), row("8", "2", "3"), row("7", null, null)), 1, 10, 3));
        for (var view : service.list(null, 1, 10).items()) {
            assertNull(view.productTitle()); assertNull(view.usageRules()); assertNull(view.shop());
        }
        verify(gateway).orderShop(3L); verify(gateway).orderProduct(2L);
    }

    @Test void ownerOutagePropagatesAfterOwnExpirationWithoutSuccessFallback() {
        when(repository.find(9L, 7L)).thenReturn(row("9", "2", "3"));
        when(gateway.orderShop(3L)).thenThrow(new BusinessException(503, "MERCHANT_AUTHORITY_UNAVAILABLE", "down"));
        assertEquals(503, assertThrows(BusinessException.class, () -> service.get(9L)).status());
        var order = inOrder(repository, gateway);
        order.verify(gateway).requireConsumer(); order.verify(repository).expire(7L);
        order.verify(repository).find(9L, 7L); order.verify(gateway).orderShop(3L);
    }

    private ConsumerVoucherQueryRepository.VoucherRow row(String id, String product, String shop) {
        var time = LocalDateTime.of(2020, 1, 1, 0, 0);
        return new ConsumerVoucherQueryRepository.VoucherRow(id, "code" + id, "1", product, shop, "PARTIALLY_USED", time, time, null);
    }
}
