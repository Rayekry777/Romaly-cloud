package com.roamly.trade.service;

import com.roamly.trade.repository.TradeRefundReadRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyList;

import com.roamly.api.product.ProductOrderPresentation;
import com.roamly.trade.exception.BusinessException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** 固定商户退款候选的订单优先、券顺序和当前商品规则。 */
class TradeRefundReadServiceTest {
    private final TradeRefundReadRepository repository = mock(TradeRefundReadRepository.class);
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final TradeRefundReadService service = new TradeRefundReadService(repository, authorities);

    @Test
    void resolvesOnlyConsumerOwnedVoucherWithoutTakingWriteLock() {
        when(repository.findConsumerVoucherOrder(7L, 81L)).thenReturn(71L);

        var result = service.resolveConsumerOrder(7L, 81L);

        assertEquals("71", result.orderId());
    }

    @Test
    void hidesMissingOrForeignConsumerVoucherAsNotFound() {
        when(repository.findConsumerVoucherOrder(7L, 81L)).thenReturn(null);
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.resolveConsumerOrder(7L, 81L));

        assertEquals("USER_VOUCHER_NOT_FOUND", error.code());
    }

    @Test
    void numericOrderWinsBeforeVoucherCodeAndReturnsOrderedVoucherRules() {
        when(repository.findOrder(10L, 71L)).thenReturn(order(71L));
        when(repository.findVouchers(10L, 71L)).thenReturn(List.of(
                voucher(81L, 31L, 1), voucher(82L, 31L, 2)));
        when(authorities.orderPresentations(List.of(31L))).thenReturn(Map.of(31L,
                new ProductOrderPresentation("31", "CASH", "代金券", null,
                        "当前商品", true, false)));

        var result = service.candidate(10L, 71L, "a".repeat(64));

        assertEquals("71", result.orderId());
        assertNull(result.matchedVoucherId());
        assertEquals(List.of("81", "82"), result.vouchers().stream().map(v -> v.voucherId()).toList());
        assertEquals(true, result.vouchers().getFirst().refundAnytime());
        verify(repository, never()).findVoucher(10L, "a".repeat(64));
    }

    @Test
    void missingNumericOrderFallsBackToVoucherCodeAndMarksMatchedVoucher() {
        when(repository.findVoucher(10L, "b".repeat(64)))
                .thenReturn(new TradeRefundReadRepository.VoucherLocator(82L, 71L));
        when(repository.findOrder(10L, 71L)).thenReturn(order(71L));
        when(repository.findVouchers(10L, 71L)).thenReturn(List.of(voucher(82L, 31L, 1)));
        when(authorities.orderPresentations(List.of(31L))).thenReturn(Map.of());

        var result = service.candidate(10L, 999L, "b".repeat(64));

        assertEquals("82", result.matchedVoucherId());
        assertEquals(false, result.vouchers().getFirst().productExists());
    }

    @Test
    void orderReferencesUseCurrentProductTitleAndPreserveMissingProducts() {
        when(repository.findOrderReferences(List.of(71L, 72L))).thenReturn(List.of(
                new TradeRefundReadRepository.OrderReference(71L, 31L),
                new TradeRefundReadRepository.OrderReference(72L, 32L)));
        when(authorities.orderPresentations(List.of(31L, 32L))).thenReturn(Map.of(31L,
                new ProductOrderPresentation("31", "CASH", "代金券", null,
                        "当前标题", true, true)));

        var result = service.orderReferences("71-72");

        assertEquals("当前标题", result.getFirst().productTitle());
        assertNull(result.getLast().productTitle());
    }

    @Test
    void oldProductPresentationProtocolFailsClosedForRefundRulesAndCurrentTitle() {
        when(repository.findOrder(10L, 71L)).thenReturn(order(71L));
        when(repository.findVouchers(10L, 71L)).thenReturn(List.of(voucher(81L, 31L, 0)));
        when(authorities.orderPresentations(List.of(31L))).thenReturn(Map.of(31L,
                new ProductOrderPresentation("31", "CASH", "代金券", null)));

        BusinessException candidate = assertThrows(BusinessException.class,
                () -> service.candidate(10L, 71L, "c".repeat(64)));
        assertEquals("PRODUCT_AUTHORITY_UNAVAILABLE", candidate.code());

        when(repository.findOrderReferences(List.of(71L))).thenReturn(List.of(
                new TradeRefundReadRepository.OrderReference(71L, 31L)));
        BusinessException reference = assertThrows(BusinessException.class,
                () -> service.orderReferences("71"));
        assertEquals("PRODUCT_AUTHORITY_UNAVAILABLE", reference.code());
    }

    @Test
    void candidateLoadsAllVoucherProductsInBoundedAuthorityBatches() {
        when(repository.findOrder(10L, 71L)).thenReturn(order(71L));
        List<TradeRefundReadRepository.Voucher> vouchers = LongStream.rangeClosed(1, 101)
                .mapToObj(id -> voucher(80L + id, 30L + id, (int) id)).toList();
        when(repository.findVouchers(10L, 71L)).thenReturn(vouchers);
        when(authorities.orderPresentations(anyList())).thenAnswer(invocation -> {
            List<Long> ids = invocation.getArgument(0);
            return ids.stream().collect(java.util.stream.Collectors.toMap(id -> id,
                    id -> new ProductOrderPresentation(id.toString(), "CASH", "代金券",
                            null, "商品" + id, true, true)));
        });

        var result = service.candidate(10L, 71L, "d".repeat(64));

        assertEquals(101, result.vouchers().size());
        verify(authorities, times(2)).orderPresentations(anyList());
    }

    private TradeRefundReadRepository.Order order(long id) {
        return new TradeRefundReadRepository.Order(id, 10L, 31L, "历史标题",
                "PAID", 2, 101L);
    }

    private TradeRefundReadRepository.Voucher voucher(long id, long productId, int sequence) {
        return new TradeRefundReadRepository.Voucher(id, productId, sequence, "1234", "UNUSED",
                LocalDateTime.of(2026, 12, 1, 0, 0));
    }
}
