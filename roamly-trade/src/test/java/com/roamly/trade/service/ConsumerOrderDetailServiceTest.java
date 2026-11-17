package com.roamly.trade.service;

import com.roamly.trade.repository.ConsumerOrderQueryRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherOrderVO;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.product.ProductOrderSummary;
import com.roamly.api.merchant.ShopOrderSummary;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 验证归属先行、历史快照、券顺序与当前展示的只读边界。 */
class ConsumerOrderDetailServiceTest {
    private final ConsumerOrderQueryRepository repository = mock(ConsumerOrderQueryRepository.class);
    private final TradeAuthorityGateway gateway = mock(TradeAuthorityGateway.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-03T10:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private final ConsumerOrderDetailService service = new ConsumerOrderDetailService(repository, gateway, clock);

    @BeforeEach void consumer() {
        var user = mock(ConsumerSummary.class);
        when(user.id()).thenReturn("7"); doReturn(user).when(gateway).requireConsumer();
    }

    @Test void identityAndOwnershipAreRequiredBeforeReadingVouchersOrOwners() {
        when(gateway.requireConsumer()).thenThrow(new BusinessException(401, "UNAUTHORIZED", "denied"));
        assertThrows(BusinessException.class, () -> service.get(1L));
        verifyNoInteractions(repository);
        consumer();
        assertEquals("ORDER_NOT_FOUND", assertThrows(BusinessException.class, () -> service.get(1L)).code());
        verify(repository).find(1L, 7L);
        verify(repository, never()).vouchers(anyLong());
        verify(gateway, never()).orderProduct(anyLong());
    }

    @Test void preservesMoneySourcesAndVoucherFactsWhileReadingCurrentProductOnce() {
        when(repository.find(1L, 7L)).thenReturn(order("2", "3"));
        var expired = LocalDateTime.of(2020, 1, 1, 0, 0);
        when(repository.vouchers(1L)).thenReturn(List.of(
                new ConsumerOrderQueryRepository.OrderVoucher("9", "code9", "1", "2", "3", "UNUSED", expired, expired, null),
                new ConsumerOrderQueryRepository.OrderVoucher("8", "code8", "1", "2", "3", "REFUNDED", expired, expired, expired)));
        when(gateway.orderProduct(2L)).thenReturn(new ProductOrderSummary("2", "3", "当前商品", "副标题",
                9000L, 12000L, 0, 9, 1, "CASH", "OFF_SALE", null, null,
                "/cover", "有效期", "使用规则", "代金券"));
        when(gateway.orderShop(3L)).thenReturn(new ShopOrderSummary("3", "停用门店", "4", "", "地址", 0));
        var result = service.get(1L);
        assertEquals("历史标题", result.order().productTitle()); assertEquals(970L, result.order().payAmount());
        assertEquals(20L, result.order().merchantSubsidyAmount()); assertEquals(10L, result.order().platformDiscountAmount());
        assertEquals("CONTENT", result.order().orderSource()); assertEquals("代金券", result.order().productTypeLabel());
        assertEquals(9000L, result.product().payAmount()); assertEquals("/cover", result.product().cover());
        assertEquals("有效期", result.product().validityText()); assertEquals("使用规则", result.product().usageRules());
        assertNull(result.product().productTypeLabel()); assertTrue(result.product().details().isEmpty());
        assertEquals(List.of("9", "8"), result.vouchers().stream().map(com.roamly.trade.vo.UserVoucherVO::id).toList());
        assertEquals("UNUSED", result.vouchers().getFirst().status()); assertEquals(expired, result.vouchers().getFirst().expireTime());
        assertEquals("code9", result.vouchers().getFirst().voucherCode()); assertEquals("使用规则", result.vouchers().getFirst().usageRules());
        assertEquals("SUCCEEDED", result.paymentStatus()); assertEquals(result.order().expireTime(), result.paymentExpireTime());
        assertEquals(LocalDateTime.of(2026, 11, 3, 18, 0), result.serverTime());
        verify(gateway).orderProduct(2L); verify(gateway).orderShop(3L);
    }

    @Test void missingAssociationsPreserveVouchersAndPaymentPresenceWithoutInventingProduct() {
        when(repository.find(1L, 7L)).thenReturn(order("2", "3"));
        when(repository.vouchers(1L)).thenReturn(List.of(
                new ConsumerOrderQueryRepository.OrderVoucher("9", "code", "1", "2", "3", "USED", null, null, null)));
        var result = service.get(1L);
        assertNull(result.product()); assertNull(result.shop()); assertNull(result.order().productType());
        assertNull(result.vouchers().getFirst().productTitle()); assertNull(result.vouchers().getFirst().shop());
        assertEquals("SUCCEEDED", result.paymentStatus());
        verify(gateway).orderProduct(2L); verify(gateway).orderShop(3L);
    }

    @Test void nullOrderAssociationsStillUseEachVoucherOwnRelationships() {
        when(repository.find(1L, 7L)).thenReturn(order(null, null));
        when(repository.vouchers(1L)).thenReturn(List.of(
                new ConsumerOrderQueryRepository.OrderVoucher("9", "code", "1", "4", "5", "USED", null, null, null)));
        when(gateway.orderProduct(4L)).thenReturn(new ProductOrderSummary("4", "5", "券商品", null,
                1L, 1L, 0, 0, 1, "PACKAGE", "OFF_SALE", null, null));
        var result = service.get(1L);
        assertNull(result.product()); assertEquals("券商品", result.vouchers().getFirst().productTitle());
        verify(gateway).orderProduct(4L); verify(gateway).orderShop(5L);
    }

    @Test void noVouchersMeansNullPaymentEvenWhenOrderPaidAndDependencyFailureIsNotSuccess() {
        when(repository.find(1L, 7L)).thenReturn(order(null, null));
        assertNull(service.get(1L).paymentStatus());
        when(repository.find(1L, 7L)).thenReturn(order("2", null));
        when(gateway.orderProduct(2L)).thenThrow(new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "down"));
        assertEquals(503, assertThrows(BusinessException.class, () -> service.get(1L)).status());
    }

    private VoucherOrderVO order(String product, String shop) {
        return new VoucherOrderVO("1", "1", "7", shop, product, "历史标题", 1, 1000L, 1000L, 20L, 10L,
                970L, "PAID", null, null, null, LocalDateTime.of(2026, 11, 4, 0, 0), null, null, null,
                "CONTENT", "CONTENT", "CONSUMER", "带货人", "/post/1");
    }
}
