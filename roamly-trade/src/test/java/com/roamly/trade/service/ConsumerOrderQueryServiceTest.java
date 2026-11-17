package com.roamly.trade.service;

import com.roamly.trade.repository.ConsumerOrderQueryRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.result.PageResult;
import com.roamly.trade.vo.VoucherOrderVO;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.product.ProductOrderPresentation;
import java.util.*;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 固定消费者归属、全候选券型筛选及历史金额与当前展示的独立口径。 */
class ConsumerOrderQueryServiceTest {
    private final TradeAuthorityGateway gateway = mock(TradeAuthorityGateway.class);
    private final ConsumerOrderQueryRepository repository = mock(ConsumerOrderQueryRepository.class);
    private final ConsumerOrderQueryService service = new ConsumerOrderQueryService(gateway, repository);
    @BeforeEach void identity() { when(gateway.requireConsumer()).thenReturn(new ConsumerSummary("7", "name", null)); }

    @Test void authenticationPrecedesBusinessValidationAndDatabase() {
        when(gateway.requireConsumer()).thenThrow(new BusinessException(401, "UNAUTHORIZED", "expired"));
        assertEquals("UNAUTHORIZED", assertThrows(BusinessException.class,
                () -> service.list("bad", "bad", 0, 0)).code());
        verifyNoInteractions(repository);
    }

    @Test void currentProductPresentationNeverOverwritesHistoricalMoneyOrSource() {
        var row = order("31");
        when(repository.list(7L, null, null, 1, 10)).thenReturn(new PageResult<>(List.of(row), 1, 10, 1));
        when(gateway.orderPresentations(List.of(31L))).thenReturn(Map.of(31L,
                new ProductOrderPresentation("31", "CASH", "代金券", "/cover")));
        var result = service.list(null, null, 1, 10).items().getFirst();
        assertEquals(970L, result.payAmount());
        assertEquals(20L, result.merchantSubsidyAmount());
        assertEquals(10L, result.platformDiscountAmount());
        assertEquals("原订单标题", result.productTitle());
        assertEquals("CONTENT", result.orderSource());
        assertEquals("带货人", result.promoterName());
        assertEquals("/cover", result.productCover());
    }

    @Test void filtersAllProductBatchesBeforeDatabaseCountAndPage() {
        var first = LongStream.rangeClosed(1, 100).boxed().toList();
        when(repository.candidates(7L, "REFUNDING", 0)).thenReturn(first);
        when(repository.candidates(7L, "REFUNDING", 100)).thenReturn(List.of(101L));
        when(gateway.orderPresentations(first)).thenReturn(Map.of());
        when(gateway.orderPresentations(List.of(101L))).thenReturn(Map.of(101L,
                new ProductOrderPresentation("101", "CASH", "代金券", null)));
        when(repository.list(7L, "REFUNDING", List.of(101L), 1, 10))
                .thenReturn(new PageResult<>(List.of(order("101")), 1, 10, 1));
        var result = service.list(" refunding ", " cash ", 1, 10);
        assertEquals(1, result.total());
        assertEquals("CASH", result.items().getFirst().productType());
        var sequence = inOrder(repository, gateway);
        sequence.verify(repository).candidates(7L, "REFUNDING", 0);
        sequence.verify(gateway).orderPresentations(first);
        sequence.verify(repository).candidates(7L, "REFUNDING", 100);
        sequence.verify(gateway).orderPresentations(List.of(101L));
        sequence.verify(repository).list(7L, "REFUNDING", List.of(101L), 1, 10);
    }

    @Test void missingProductsDoNotRemoveUnfilteredOrdersAndEmptyPagesSkipProduct() {
        when(repository.list(7L, "PAID", null, 1, 10)).thenReturn(new PageResult<>(List.of(order("31")), 1, 10, 1));
        when(gateway.orderPresentations(List.of(31L))).thenReturn(Map.of());
        var result = service.list("paid", null, 1, 10);
        assertEquals(1, result.total()); assertNull(result.items().getFirst().productType());
        when(repository.list(7L, null, null, Integer.MAX_VALUE, 100))
                .thenReturn(new PageResult<>(List.of(), Integer.MAX_VALUE, 100, 1));
        service.list(null, null, Integer.MAX_VALUE, 100);
        verify(gateway, times(1)).orderPresentations(anyList());
    }

    @Test void invalidStatusTypeAndPageNeverReachDatabase() {
        assertEquals("INVALID_STATUS", assertThrows(BusinessException.class,
                () -> service.list("nonsense", null, 1, 10)).code());
        assertEquals("INVALID_PRODUCT_TYPE", assertThrows(BusinessException.class,
                () -> service.list(null, "nonsense", 1, 10)).code());
        assertEquals("INVALID_PAGE", assertThrows(BusinessException.class,
                () -> service.list(null, null, 0, 10)).code());
        verifyNoInteractions(repository);
    }
    private VoucherOrderVO order(String productId) {
        return new VoucherOrderVO("1", "1", "7", "9", productId, "原订单标题", 1, 1000L, 1000L,
                20L, 10L, 970L, "PAID", null, null, null, null, null, null, null,
                "CONTENT", "CONTENT", "CONSUMER", "带货人", "/post/1");
    }
}
