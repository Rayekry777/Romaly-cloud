package com.roamly.trade.service;

import com.roamly.trade.repository.AdminOrderQueryRepository;
import com.roamly.trade.security.TradeAdminAuthorityService;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherOrderVO;
import com.roamly.api.merchant.ShopOrderSummary;
import com.roamly.api.product.ProductOrderSummary;
import java.time.*;
import org.junit.jupiter.api.Test;

/** 固定订单快照与当前摘要的隔离、缺失展示和原默认字段。 */
class AdminOrderDetailServiceTest {
    private final TradeAdminAuthorityService authority = mock(TradeAdminAuthorityService.class);
    private final AdminOrderQueryRepository repository = mock(AdminOrderQueryRepository.class);
    private final TradeAuthorityGateway gateway = mock(TradeAuthorityGateway.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-03T10:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private final AdminOrderDetailService service = new AdminOrderDetailService(authority, repository, gateway, clock);

    @Test void neverQueriesResourcesBeforeAuthorityAndOrderExistence() {
        when(authority.current()).thenThrow(new BusinessException(403, "ADMIN_FORBIDDEN", "denied"));
        assertThrows(BusinessException.class, () -> service.get(1L));
        verifyNoInteractions(repository, gateway);
        reset(authority);
        assertEquals("ORDER_NOT_FOUND", assertThrows(BusinessException.class, () -> service.get(1L)).code());
        verifyNoInteractions(gateway);
    }

    @Test void currentProductDoesNotOverwriteHistoricalOrderAndInactiveShopStillDisplays() {
        var order = order("2", "3");
        when(repository.find(1L)).thenReturn(order);
        when(gateway.orderProduct(2L)).thenReturn(new ProductOrderSummary("2", "3", "当前商品", "副标题",
                9000L, 12000L, 0, 9, 1, "CASH", "OFF_SALE", null, null));
        when(gateway.orderShop(3L)).thenReturn(new ShopOrderSummary("3", "停用门店", "4", " cover ", "路1号", 0));
        var result = service.get(1L);
        assertSame(order, result.order());
        assertEquals("原订单标题", result.order().productTitle());
        assertEquals(100L, result.order().payAmount());
        assertEquals("当前商品", result.product().title());
        assertEquals(9000L, result.product().payAmount());
        assertEquals("OFF_SALE", result.product().status());
        assertEquals(" cover ", result.shop().cover());
        assertEquals(LocalDateTime.of(2026, 11, 3, 18, 0), result.serverTime());
        assertEquals(order.expireTime(), result.paymentExpireTime());
        assertNull(result.paymentStatus());
        assertTrue(result.vouchers().isEmpty());
        assertTrue(result.product().details().isEmpty());
        assertTrue(result.product().packageItems().isEmpty());
        assertNull(result.product().cover());
    }

    @Test void absentAssociationsSkipCallsAndDeletedResourcesRemainNull() {
        when(repository.find(1L)).thenReturn(order(null, null));
        var result = service.get(1L);
        assertNull(result.product()); assertNull(result.shop());
        verifyNoInteractions(gateway);
        when(repository.find(1L)).thenReturn(order("2", "3"));
        assertNull(service.get(1L).product());
        verify(gateway).orderProduct(2L);
        verify(gateway).orderShop(3L);
    }

    @Test void authorityDependencyFailureCannotBecomeSuccessfulEmptySummary() {
        when(repository.find(1L)).thenReturn(order("2", "3"));
        when(gateway.orderProduct(2L)).thenThrow(new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "unavailable"));
        assertEquals(503, assertThrows(BusinessException.class, () -> service.get(1L)).status());
        verify(gateway, never()).orderShop(anyLong());
    }

    private VoucherOrderVO order(String productId, String shopId) {
        return new VoucherOrderVO("1", "1", "9", shopId, productId, "原订单标题", 1, 100L,
                100L, 0L, 0L, 100L, "PAID", null, null, null,
                LocalDateTime.of(2026, 11, 4, 0, 0), null, null, null, null, null, null, null, null);
    }
}
